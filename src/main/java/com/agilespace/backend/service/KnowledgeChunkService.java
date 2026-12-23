package com.agilespace.backend.service;

import com.agilespace.backend.domain.EmbeddingConverter;
import com.agilespace.backend.domain.KnowledgeChunk;
import com.agilespace.backend.domain.KnowledgeDocument;
import com.agilespace.backend.dto.KnowledgeSearchDtos.*;
import com.agilespace.backend.repository.KnowledgeChunkRepository;
import com.agilespace.backend.repository.KnowledgeRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Trechos da Base de Conhecimento: reconstrução ao ingerir, fila de embeddings pendentes e busca híbrida
 * (texto Postgres + similaridade vetorial, combinadas por RRF).
 * <p>
 * O embedding NÃO é gerado aqui: quem tem o modelo (o Hub ou o frontend, com
 * paraphrase-multilingual-MiniLM-L12-v2, 384 dims, normalizado) busca os pendentes, calcula e devolve. Sem
 * embeddings a busca funciona só por texto. A similaridade é feita em memória (produto escalar): suficiente
 * para alguns milhares de trechos; trocar por pgvector depois não muda o contrato.
 */
@Service
@RequiredArgsConstructor
public class KnowledgeChunkService {

    /** Dimensão do modelo de embedding em uso; vetores de outro tamanho são recusados. */
    public static final int EMBEDDING_DIMS = 384;
    public static final int MAX_PENDING_BATCH = 200;
    public static final int BACKFILL_BATCH = 100;
    static final int DEFAULT_K = 8;
    static final int MAX_K = 50;
    static final int RRF_K = 60;
    static final int CANDIDATES = 60;
    static final int MAX_CANDIDATES = 120;
    static final int MAX_PER_DOC = 2;
    static final double EXACT_TITLE_BOOST = 0.05;
    static final double PARTIAL_TITLE_BOOST = 0.02;
    static final double ROUTE_METHOD_BOOST = 0.05;
    static final double ROUTE_PATH_BOOST = 0.03;
    static final float MIN_SIMILARITY = 0.2f;
    static final Set<String> LISTED = Set.of("published", "indexed");

    private final KnowledgeChunkRepository chunkRepository;
    private final KnowledgeRepository knowledgeRepository;
    private final NamedParameterJdbcTemplate jdbc;

    // ---------- Reconstrução ----------

    /**
     * Regrava os trechos do documento. Trecho com o mesmo caminho+texto de um já existente herda o embedding
     * (não precisa recalcular quando só outra seção mudou).
     */
    @Transactional
    public int rebuild(KnowledgeDocument doc) {
        List<KnowledgeChunker.Chunk> fresh = KnowledgeChunker.chunk(KnowledgeHtml.toText(doc.getContent()));
        Map<String, float[]> reusable = new HashMap<>();
        for (KnowledgeChunk old : chunkRepository.findByDocumentIdOrderByOrdinalAsc(doc.getId())) {
            if (old.getEmbedding() != null) {
                reusable.putIfAbsent(hashAtual(doc.getTitle(), old), old.getEmbedding());
            }
        }
        chunkRepository.deleteAllByDocumentId(doc.getId());
        List<KnowledgeChunk> toSave = new ArrayList<>();
        for (KnowledgeChunker.Chunk c : fresh) {
            String h = textHash(doc.getTitle(), c.headingPath(), c.text());
            toSave.add(KnowledgeChunk.builder().documentId(doc.getId()).ordinal(c.ordinal())
                    .headingPath(blankToNull(c.headingPath())).text(c.text()).textHash(h)
                    .embedding(reusable.get(h)).build());
        }
        chunkRepository.saveAll(toSave);
        return toSave.size();
    }

    /** Refaz os trechos só se eles não descrevem mais o texto atual (artigo editado antes da v4.58). */
    @Transactional
    public boolean refreshIfStale(UUID documentId) {
        KnowledgeDocument doc = knowledgeRepository.findById(documentId).orElse(null);
        if (doc == null || doc.getContent() == null) return false;
        List<String> atual = KnowledgeChunker.chunk(KnowledgeHtml.toText(doc.getContent())).stream()
                .map(c -> textHash(doc.getTitle(), c.headingPath(), c.text())).toList();
        List<KnowledgeChunk> trechos = chunkRepository.findByDocumentIdOrderByOrdinalAsc(documentId);
        if (atual.equals(trechos.stream().map(c -> hashAtual(doc.getTitle(), c)).toList())) {
            // Só a chave é da fórmula antiga: troca a chave e mantém trecho, id e vetor.
            trechos.forEach(c -> c.setTextHash(hashAtual(doc.getTitle(), c)));
            return false;
        }
        rebuild(doc);
        return true;
    }

    /**
     * Gera trechos dos documentos que ainda não têm (os criados pela UI antes da ingestão). Em lotes de
     * {@value #BACKFILL_BATCH} por chamada; devolve quantos processou e se ainda restam.
     */
    @Transactional
    public BackfillResponse backfill() {
        List<KnowledgeDocument> docs = knowledgeRepository.findWithoutChunks(PageRequest.of(0, BACKFILL_BATCH + 1));
        boolean more = docs.size() > BACKFILL_BATCH;
        int processed = 0;
        int chunks = 0;
        for (KnowledgeDocument d : docs.subList(0, Math.min(docs.size(), BACKFILL_BATCH))) {
            chunks += rebuild(d);
            processed++;
        }
        return new BackfillResponse(processed, chunks, more);
    }

    @Transactional
    public void remove(UUID documentId) {
        chunkRepository.deleteAllByDocumentId(documentId);
    }

    // ---------- Embeddings pendentes ----------

    @Transactional(readOnly = true)
    public List<PendingChunk> pending(Integer limit) {
        int n = limit == null ? 100 : Math.max(1, Math.min(limit, MAX_PENDING_BATCH));
        List<KnowledgeChunk> chunks = chunkRepository.findPending(PageRequest.of(0, n));
        Map<UUID, KnowledgeDocument> docs = knowledgeRepository
                .findAllById(chunks.stream().map(KnowledgeChunk::getDocumentId).collect(Collectors.toSet()))
                .stream().collect(Collectors.toMap(KnowledgeDocument::getId, d -> d));
        return chunks.stream().map(c -> {
            KnowledgeDocument d = docs.get(c.getDocumentId());
            return new PendingChunk(c.getId().toString(), c.getDocumentId().toString(),
                    embeddingInput(d == null ? null : d.getTitle(), c.getHeadingPath(), c.getText()));
        }).toList();
    }

    /** Texto que deve virar embedding: título, caminho da seção e o trecho. */
    public static String embeddingInput(String title, String headingPath, String text) {
        StringBuilder sb = new StringBuilder();
        if (title != null && !title.isBlank()) {
            sb.append(title.trim()).append('\n');
        }
        if (headingPath != null && !headingPath.isBlank()) {
            sb.append(headingPath.trim()).append('\n');
        }
        return sb.append(text).toString();
    }

    @Transactional
    public FillResponse fill(List<EmbeddingFill> items) {
        if (items == null || items.isEmpty()) {
            throw bad("Informe 'items'.");
        }
        if (items.size() > MAX_PENDING_BATCH) {
            throw bad("No máximo " + MAX_PENDING_BATCH + " embeddings por requisição.");
        }
        List<String> rejected = new ArrayList<>();
        Map<UUID, float[]> valid = new LinkedHashMap<>();
        for (EmbeddingFill it : items) {
            UUID id = parseUuid(it == null ? null : it.chunkId());
            float[] vec = id == null ? null : toVector(it.embedding());
            if (id == null || vec == null) {
                rejected.add(it == null ? "null" : String.valueOf(it.chunkId()));
            } else {
                valid.put(id, vec);
            }
        }
        int updated = 0;
        for (KnowledgeChunk c : chunkRepository.findByIdIn(valid.keySet())) {
            c.setEmbedding(valid.remove(c.getId()));
            updated++;
        }
        valid.keySet().forEach(id -> rejected.add(id.toString()));
        return new FillResponse(updated, rejected);
    }

    // ---------- Busca ----------

    @Transactional(readOnly = true)
    public SearchResponse search(SearchRequest req) {
        if (req == null) {
            throw bad("Corpo obrigatório.");
        }
        int k = req.k() == null ? DEFAULT_K : Math.max(1, Math.min(req.k(), MAX_K));
        String tsq = toTsQuery(req.query());
        float[] qvec = req.embedding() == null || req.embedding().isEmpty() ? null : toVector(req.embedding());
        if (req.embedding() != null && !req.embedding().isEmpty() && qvec == null) {
            throw bad("embedding deve ter " + EMBEDDING_DIMS + " números.");
        }
        if (tsq == null && qvec == null) {
            throw bad("Informe 'query' (texto) e/ou 'embedding'.");
        }
        Filter f = new Filter(req.docType(), req.source(), req.module());

        List<UUID> textRanked = tsq == null ? List.of() : textSearch(tsq, f);
        List<UUID> vectorRanked = qvec == null ? List.of() : vectorSearch(qvec, f);
        String mode = tsq != null && qvec != null ? "hybrid" : tsq != null ? "text" : "vector";

        String q = req.query() == null ? null : req.query().trim().toLowerCase();
        Map<UUID, Double> boosts = new HashMap<>();
        if (q != null && !q.isEmpty() && q.length() <= 255) {
            titleExact(q, f).forEach(id -> boosts.merge(id, EXACT_TITLE_BOOST, Math::max));
        }
        // Rota citada no meio da pergunta ("... PUT /embalagem/salvar ..."): documentos cujo título ou externalId
        // contém a rota entram nos candidatos e sobem, mesmo que a pergunta inteira não esteja no título.
        Map<String, Double> needles = routeNeedles(req.query());
        if (!needles.isEmpty()) {
            routeDocs(needles, f).forEach((id, b) -> boosts.merge(id, b, Math::max));
        }

        // Candidatos além de k: o limite por documento e o reforço de título descartam/reordenam trechos.
        List<Fused> fused = fuse(textRanked, vectorRanked, boosts, Math.min(MAX_CANDIDATES, k * 5));
        return new SearchResponse(mode, rerank(loadHits(fused), q, k));
    }

    /**
     * Reforça título/externalId que contêm a pergunta inteira (o exato já entra reforçado na fusão) e limita a
     * MAX_PER_DOC trechos por documento, para um documento não ocupar a lista inteira. Devolve no máximo k.
     */
    static List<Hit> rerank(List<Hit> hits, String query, int k) {
        List<Hit> scored = new ArrayList<>();
        boolean usable = query != null && query.length() >= 3;
        for (Hit h : hits) {
            double boost = 0;
            if (usable) {
                String title = h.title() == null ? "" : h.title().toLowerCase();
                String ext = h.externalId() == null ? "" : h.externalId().toLowerCase();
                boolean isExact = title.equals(query) || ext.equals(query);
                if (!isExact && (title.contains(query) || ext.contains(query))) {
                    boost = PARTIAL_TITLE_BOOST;
                }
            }
            scored.add(boost == 0 ? h : new Hit(h.chunkId(), h.documentId(), h.docType(), h.externalId(), h.title(),
                    h.headingPath(), h.text(), h.sourceUrl(), h.source(), h.module(), h.version(), h.score() + boost,
                    h.textRank(), h.vectorRank()));
        }
        scored.sort(Comparator.comparingDouble(Hit::score).reversed());
        Map<String, Integer> perDoc = new HashMap<>();
        List<Hit> out = new ArrayList<>();
        for (Hit h : scored) {
            if (perDoc.merge(h.documentId(), 1, Integer::sum) <= MAX_PER_DOC) {
                out.add(h);
                if (out.size() == k) {
                    break;
                }
            }
        }
        return out;
    }

    record Fused(UUID id, double score, Integer textRank, Integer vectorRank) {
    }

    static List<Fused> fuse(List<UUID> textRanked, List<UUID> vectorRanked, int k) {
        return fuse(textRanked, vectorRanked, Set.of(), k);
    }

    /**
     * Reciprocal Rank Fusion: soma 1/(60+posição) de cada lista em que o trecho aparece. Trechos de documento
     * cujo título ou externalId é igual à pergunta entram nos candidatos mesmo sem aparecer nas listas e levam
     * EXACT_TITLE_BOOST (maior que o RRF máximo, ~0,033): quem digita o nome exato quer aquele documento.
     */
    static List<Fused> fuse(List<UUID> textRanked, List<UUID> vectorRanked, Set<UUID> exactTitle, int k) {
        Map<UUID, Double> boosts = new HashMap<>();
        exactTitle.forEach(id -> boosts.put(id, EXACT_TITLE_BOOST));
        return fuse(textRanked, vectorRanked, boosts, k);
    }

    /** Como acima, com reforço próprio por trecho (título exato, rota com método, rota sem método). */
    static List<Fused> fuse(List<UUID> textRanked, List<UUID> vectorRanked, Map<UUID, Double> boosts, int k) {
        Map<UUID, Integer> tr = new HashMap<>();
        Map<UUID, Integer> vr = new HashMap<>();
        for (int i = 0; i < textRanked.size(); i++) {
            tr.putIfAbsent(textRanked.get(i), i + 1);
        }
        for (int i = 0; i < vectorRanked.size(); i++) {
            vr.putIfAbsent(vectorRanked.get(i), i + 1);
        }
        Set<UUID> all = new LinkedHashSet<>(textRanked);
        all.addAll(vectorRanked);
        all.addAll(boosts.keySet());
        return all.stream()
                .map(id -> {
                    double s = 0;
                    if (tr.containsKey(id)) s += 1.0 / (RRF_K + tr.get(id));
                    if (vr.containsKey(id)) s += 1.0 / (RRF_K + vr.get(id));
                    s += boosts.getOrDefault(id, 0.0);
                    return new Fused(id, s, tr.get(id), vr.get(id));
                })
                .sorted(Comparator.comparingDouble(Fused::score).reversed())
                .limit(k)
                .toList();
    }

    /** Palavras da pergunta unidas por OR (websearch_to_tsquery): recall alto, o ts_rank_cd ordena. */
    static String toTsQuery(String query) {
        if (query == null || query.isBlank()) {
            return null;
        }
        Set<String> words = new LinkedHashSet<>();
        for (String w : query.toLowerCase().split("[^\\p{L}\\p{N}]+")) {
            if (w.length() >= 2 && words.size() < 20) {
                words.add(w);
            }
        }
        return words.isEmpty() ? null : String.join(" or ", words);
    }

    private record Filter(String docType, String source, String module) {
    }

    private String where(Filter f, MapSqlParameterSource p) {
        StringBuilder sb = new StringBuilder(" d.status IN ('published','indexed')");
        if (blankToNull(f.docType()) != null) {
            sb.append(" AND d.doc_type = :docType");
            p.addValue("docType", f.docType().trim());
        }
        if (blankToNull(f.source()) != null) {
            sb.append(" AND d.source = :source");
            p.addValue("source", f.source().trim());
        }
        if (blankToNull(f.module()) != null) {
            sb.append(" AND d.module_name = :module");
            p.addValue("module", f.module().trim());
        }
        return sb.toString();
    }

    private List<UUID> textSearch(String tsq, Filter f) {
        MapSqlParameterSource p = new MapSqlParameterSource("tsq", tsq).addValue("lim", CANDIDATES);
        String sql = "SELECT c.id FROM knowledge_chunk c JOIN knowledge_kb d ON d.id = c.document_id, "
                + "websearch_to_tsquery('portuguese', :tsq) AS q(query) "
                + "WHERE c.tsv @@ q.query AND" + where(f, p)
                + " ORDER BY ts_rank_cd(c.tsv, q.query) DESC, c.id LIMIT :lim";
        return jdbc.query(sql, p, (rs, i) -> rs.getObject("id", UUID.class));
    }

    private static final Pattern METHOD_ROUTE = Pattern.compile(
            "\\b(get|put|post|delete|patch)\\s+(/[A-Za-z0-9_\\-{}:.~%/]*[A-Za-z0-9_\\-}])", Pattern.CASE_INSENSITIVE);
    private static final Pattern BARE_ROUTE = Pattern.compile(
            "(?<![\\w/:.])(/[A-Za-z][A-Za-z0-9_\\-{}:.~%/]*[A-Za-z0-9_\\-}])");

    /**
     * Rotas citadas na pergunta, em minúsculas, com o reforço de cada uma: "put /embalagem/salvar" (método +
     * caminho, ROUTE_METHOD_BOOST) e "/embalagem/salvar" (só o caminho, ROUTE_PATH_BOOST). No máximo 4; caminhos
     * com menos de 4 caracteres ("/a") são ignorados por casarem com quase tudo.
     */
    static Map<String, Double> routeNeedles(String query) {
        Map<String, Double> out = new LinkedHashMap<>();
        if (query == null || query.isBlank()) {
            return out;
        }
        Matcher m = METHOD_ROUTE.matcher(query);
        while (m.find() && out.size() < 4) {
            String path = m.group(2).toLowerCase();
            if (path.length() >= 4) {
                out.putIfAbsent(m.group(1).toLowerCase() + " " + path, ROUTE_METHOD_BOOST);
                out.putIfAbsent(path, ROUTE_PATH_BOOST);
            }
        }
        Matcher b = BARE_ROUTE.matcher(query);
        while (b.find() && out.size() < 4) {
            String path = b.group(1).toLowerCase();
            if (path.length() >= 4) {
                out.putIfAbsent(path, ROUTE_PATH_BOOST);
            }
        }
        return out;
    }

    /** Primeiros trechos de documentos cujo título ou externalId contém alguma das rotas; id -> reforço. */
    private Map<UUID, Double> routeDocs(Map<String, Double> needles, Filter f) {
        MapSqlParameterSource p = new MapSqlParameterSource();
        StringBuilder cond = new StringBuilder();
        List<String> keys = new ArrayList<>(needles.keySet());
        for (int i = 0; i < keys.size(); i++) {
            if (i > 0) {
                cond.append(" OR ");
            }
            cond.append("lower(d.title) LIKE :n").append(i).append(" ESCAPE '!' OR lower(coalesce(d.external_id, '')) LIKE :n")
                    .append(i).append(" ESCAPE '!'");
            p.addValue("n" + i, "%" + escapeLike(keys.get(i)) + "%");
        }
        String sql = "SELECT c.id, lower(d.title) AS t, lower(coalesce(d.external_id, '')) AS e "
                + "FROM knowledge_chunk c JOIN knowledge_kb d ON d.id = c.document_id "
                + "WHERE (" + cond + ") AND" + where(f, p) + " ORDER BY c.ordinal LIMIT 12";
        Map<UUID, Double> out = new LinkedHashMap<>();
        jdbc.query(sql, p, rs -> {
            String t = rs.getString("t");
            String e = rs.getString("e");
            double best = 0;
            for (Map.Entry<String, Double> n : needles.entrySet()) {
                if (t.contains(n.getKey()) || e.contains(n.getKey())) {
                    best = Math.max(best, n.getValue());
                }
            }
            if (best > 0) {
                out.put(rs.getObject("id", UUID.class), best);
            }
        });
        return out;
    }

    private static String escapeLike(String s) {
        return s.replace("!", "!!").replace("%", "!%").replace("_", "!_");
    }

    /** Primeiros trechos de documentos cujo título ou externalId é exatamente a pergunta (minúsculas). */
    private Set<UUID> titleExact(String q, Filter f) {
        MapSqlParameterSource p = new MapSqlParameterSource("q", q);
        String sql = "SELECT c.id FROM knowledge_chunk c JOIN knowledge_kb d ON d.id = c.document_id "
                + "WHERE (lower(d.title) = :q OR lower(d.external_id) = :q) AND" + where(f, p)
                + " ORDER BY c.ordinal LIMIT 3";
        return new LinkedHashSet<>(jdbc.query(sql, p, (rs, i) -> rs.getObject("id", UUID.class)));
    }

    private List<UUID> vectorSearch(float[] q, Filter f) {
        MapSqlParameterSource p = new MapSqlParameterSource();
        String sql = "SELECT c.id, c.embedding FROM knowledge_chunk c JOIN knowledge_kb d ON d.id = c.document_id "
                + "WHERE c.embedding IS NOT NULL AND" + where(f, p);
        EmbeddingConverter conv = new EmbeddingConverter();
        List<Map.Entry<UUID, Float>> scored = new ArrayList<>();
        jdbc.query(sql, p, rs -> {
            float[] v = conv.convertToEntityAttribute(rs.getString("embedding"));
            if (v != null && v.length == q.length) {
                float s = dot(v, q);
                if (s >= MIN_SIMILARITY) {
                    scored.add(Map.entry(rs.getObject("id", UUID.class), s));
                }
            }
        });
        scored.sort((a, b) -> Float.compare(b.getValue(), a.getValue()));
        return scored.stream().limit(CANDIDATES).map(Map.Entry::getKey).toList();
    }

    private List<Hit> loadHits(List<Fused> fused) {
        if (fused.isEmpty()) {
            return List.of();
        }
        Map<UUID, Hit> byId = new HashMap<>();
        Map<UUID, Fused> meta = fused.stream().collect(Collectors.toMap(Fused::id, x -> x));
        String sql = "SELECT c.id, c.document_id, c.heading_path, c.text, d.doc_type, d.external_id, d.title, "
                + "d.source_url, d.source, d.module_name, d.doc_version "
                + "FROM knowledge_chunk c JOIN knowledge_kb d ON d.id = c.document_id WHERE c.id IN (:ids)";
        jdbc.query(sql, new MapSqlParameterSource("ids", meta.keySet()), rs -> {
            UUID id = rs.getObject("id", UUID.class);
            Fused fz = meta.get(id);
            byId.put(id, new Hit(id.toString(), rs.getString("document_id"), rs.getString("doc_type"),
                    rs.getString("external_id"), rs.getString("title"), rs.getString("heading_path"),
                    rs.getString("text"), rs.getString("source_url"), rs.getString("source"),
                    rs.getString("module_name"), rs.getString("doc_version"), fz.score(), fz.textRank(),
                    fz.vectorRank()));
        });
        return fused.stream().map(x -> byId.get(x.id())).filter(Objects::nonNull).toList();
    }

    // ---------- Utilidades ----------

    static float dot(float[] a, float[] b) {
        float s = 0f;
        for (int i = 0; i < a.length; i++) {
            s += a[i] * b[i];
        }
        return s;
    }

    /** Vetor válido: exatamente EMBEDDING_DIMS números finitos. */
    static float[] toVector(List<Double> raw) {
        if (raw == null || raw.size() != EMBEDDING_DIMS) {
            return null;
        }
        float[] out = new float[raw.size()];
        for (int i = 0; i < out.length; i++) {
            Double d = raw.get(i);
            if (d == null || d.isNaN() || d.isInfinite()) {
                return null;
            }
            out[i] = d.floatValue();
        }
        return out;
    }

    /**
     * Chave de reaproveitamento do embedding. Inclui o TÍTULO porque o texto embedado é título + caminho + trecho
     * (ver embeddingInput): se só o título mudar, o embedding antigo ficou desatualizado e o trecho volta à fila.
     */
    static String textHash(String title, String headingPath, String text) {
        return sha256((title == null ? "" : title.trim()) + "\n" + legacyKey(headingPath, text));
    }

    private static String legacyKey(String headingPath, String text) {
        return (headingPath == null ? "" : headingPath) + "\n" + text;
    }

    /**
     * Chave do trecho gravado, na fórmula de hoje. Os primeiros trechos foram gravados sem o título na chave: o texto e o
     * vetor deles continuam valendo, então não podem ser tratados como desatualizados (isso já apagou vetores).
     */
    private static String hashAtual(String title, KnowledgeChunk c) {
        return sha256(legacyKey(c.getHeadingPath(), c.getText())).equals(c.getTextHash())
                ? textHash(title, c.getHeadingPath(), c.getText()) : c.getTextHash();
    }

    private static String sha256(String s) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static UUID parseUuid(String s) {
        try {
            return s == null ? null : UUID.fromString(s);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    private static ResponseStatusException bad(String msg) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, msg);
    }
}

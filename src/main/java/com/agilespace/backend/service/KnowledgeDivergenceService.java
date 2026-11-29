package com.agilespace.backend.service;

import com.agilespace.backend.domain.KnowledgeDocRelation;
import com.agilespace.backend.domain.KnowledgeDocument;
import com.agilespace.backend.dto.KnowledgeDivergenceDtos.DocRef;
import com.agilespace.backend.dto.KnowledgeDivergenceDtos.Pair;
import com.agilespace.backend.dto.KnowledgeDivergenceDtos.Report;
import com.agilespace.backend.repository.KnowledgeDocRelationRepository;
import com.agilespace.backend.repository.KnowledgeRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Divergências código x TDN sem LLM: para cada par ligado por related (um doc source=code e um source=tdn),
 * extrai identificadores técnicos de cada lado e compara os conjuntos. Barato, determinístico e verificável;
 * não entende o sentido do texto. Para julgar o que realmente diverge, use o contexto do /ask com
 * mixedSources=true e um LLM sobre os pares de menor similaridade.
 * <p>
 * Só entram identificadores que um doc de TDN também costuma citar: rotas, campos de DTO/JSON (lowerCamel e
 * snake_case) e nomes de tabela. Ficam de fora o que só existe no código (caminhos de arquivo, trechos de Java,
 * SQL e XML em blocos de código, anotações, nomes de classe e de bean), que dominava a similaridade.
 */
@Service
@RequiredArgsConstructor
public class KnowledgeDivergenceService {

    static final int MAX_LIST = 30;
    static final int MAX_UNLINKED = 50;
    static final int MAX_IDENTIFIERS = 2000;
    static final double ALIGNED_MIN = 0.7;
    static final double REVIEW_MIN = 0.3;
    static final Set<String> LISTED = Set.of("published", "indexed");

    // /pedidos/{id}, /api/v1/itens, :id, {id}: caminho de rota (começa com /, tem letra, sem espaços)
    // '<' antes da barra é tag de fechamento XML ("</bean>"), não rota
    private static final Pattern ROUTE = Pattern.compile("(?<![\\w/:.<])/[A-Za-z][A-Za-z0-9_\\-{}:.]*(?:/[A-Za-z0-9_\\-{}:.]+)*");
    // Tabela de campos do TDN exportada sem separador: "pcdesconto.codclinumber(9)clientIdCódigo do Cliente". O campo
    // JSON vem logo depois de "tipo(N)" e a descrição começa colada no fim dele ("clientIdC...").
    private static final Pattern CELL_FIELD = Pattern.compile(
            "(?i:number|varchar2?|nvarchar2?|char|nchar|date|integer|decimal|numeric|float)\\(\\d+(?:,\\s*\\d+)?\\)([a-z][A-Za-z0-9]*)");
    // campo + "pc" + tabela do Winthor colados pela exportação do TDN ("clientIdPcprecoprom"): valor + nome da tabela
    private static final Pattern TABLE_SUFFIX = Pattern.compile("^[a-z0-9]+pc[a-z]{4,}$");
    // `algo` em crase
    private static final Pattern BACKTICK = Pattern.compile("`([^`\\n]{2,80})`");
    // lowerCamel com ao menos uma maiúscula interna: codigoProduto, createOrder (classes PascalCase ficam de fora)
    private static final Pattern CAMEL = Pattern.compile("\\b[a-z][a-z0-9]*(?:[A-Z][A-Za-z0-9]*)+\\b");
    // snake_case com ao menos um underscore: tabelas e colunas
    private static final Pattern SNAKE = Pattern.compile("\\b[a-z][a-z0-9]*(?:_[a-z0-9]+)+\\b");
    private static final Pattern PATH_PARAM = Pattern.compile("\\{[^}/]*}|:[A-Za-z_][A-Za-z0-9_]*");
    // bloco cercado: ```lang ... ```
    private static final Pattern FENCE = Pattern.compile("```([A-Za-z0-9_+-]*)[^\\n]*\\n(.*?)```", Pattern.DOTALL);
    // forma de identificador aceita dentro de crases
    private static final Pattern BACKTICK_IDENT = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");
    private static final Pattern FILE_EXT = Pattern.compile(
            ".*\\.(java|kt|xml|sql|md|ya?ml|properties|gradle|class|jar|sh|txt|csv|log)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern BEAN_SUFFIX = Pattern.compile(
            ".*(Service|Repository|Controller|Mapper|Impl|Dto|Exception|Util|Utils|Config|Factory|Handler)$");
    // nome de método (verbo + Maiúscula): consultarPrecoFixo, getProduto. Campos de contrato raramente começam assim.
    private static final Pattern METHOD_NAME = Pattern.compile(
            "^(consultar|buscar|listar|salvar|atualizar|excluir|deletar|criar|obter|inserir|alterar|validar|processar|gerar|"
                    + "calcular|enviar|receber|carregar|get|set|find|save|fetch|validate|process|build|handle)[A-Z].*$");
    // máscara de data/hora que parece identificador: ddTHH, yyyyMMdd
    private static final Pattern DATE_FORMAT = Pattern.compile("^[ymdhst]{3,12}$");
    // divisão em "corcovas" do camelCase e em underscores
    private static final Pattern CAMEL_HUMPS = Pattern.compile("(?<=[a-z0-9])(?=[A-Z])|_");

    static final int MAX_TOKEN = 40;
    static final int MAX_HUMPS = 4;

    /**
     * Nível INFORMATIVO: campos do envelope de resposta, paginação e erro padrão. Estão em quase toda API, então
     * não entram na similaridade nem no status; mas fazem parte do contrato (o TDN documentar "detailedMessage" e o
     * código não devolver é divergência), então nunca somem: vão para informativeOnlyInCode/informativeOnlyInTdn.
     */
    static final Set<String> ENVELOPE_FIELDS = Set.of("data", "message", "success", "hasnext",
            "content", "parselastchange", "items", "total", "totalelements", "totalpages",
            "pagesize", "pagenumber", "page", "size", "error", "errors", "timestamp", "hasprevious", "offset", "limit",
            "result", "results", "code", "detailedmessage", "pageable", "number", "order");

    /**
     * Nível DESCARTADO: o que nunca é contrato. Literais, métodos da biblioteca Java que aparecem em trechos de
     * código dos docs (String.valueOf...), tipos Java ("`boolean`", "`int`", "dto", "enum") e "pageid", que vem do
     * parâmetro de URL da própria página do TDN, não da API.
     * <p>
     * "active", "status" e "lastchange" NÃO estão no envelope: nos docs reais costumam ser campo de negócio
     * (situação do registro, data da última alteração). Entram na similaridade como qualquer campo.
     */
    static final Set<String> DISCARD_FIELDS = Set.of("true", "false", "null", "pageid",
            "valueof", "tostring", "hashcode", "isempty", "isblank", "isnull", "nonnull", "equalsignorecase",
            "orelse", "ifpresent", "ofnullable",
            "boolean", "int", "long", "double", "float", "short", "byte", "char", "void", "string", "object", "dto",
            "enum", "record");

    /** Rotas que são resto de XML/Spring ("<bean>"), não endpoint. */
    static final Set<String> IGNORED_ROUTES = Set.of("/bean", "/beans");

    /** Menor rota (com a barra) que pode absorver outras por contenção: "/v1" ou "/api" casariam com tudo. */
    static final int MIN_ROUTE_MATCH = 5;

    /** Token comprido com tipo de coluna em português no meio: coluna do TDN colada ("codMarcaInteiroBrandCode"). */
    static final int GLUED_MIN_LENGTH = 16;

    /** Tipos de coluna do TDN em português: aparecem colados a nomes quando a tabela é exportada sem separador. */
    static final Set<String> TYPE_WORDS = Set.of("inteiro", "texto", "numerico", "numérico", "decimal", "booleano",
            "caractere", "varchar");

    private final KnowledgeRepository knowledgeRepository;
    private final KnowledgeDocRelationRepository relationRepository;

    @Transactional(readOnly = true)
    public Report report(String module, Integer limit) {
        int max = limit == null ? 50 : Math.max(1, Math.min(limit, 200));
        String mod = module == null || module.isBlank() ? null : module.trim();

        List<KnowledgeDocRelation> relations = relationRepository.findAll();
        Set<UUID> ids = new HashSet<>();
        relations.forEach(r -> {
            ids.add(r.getDocumentId());
            ids.add(r.getRelatedDocumentId());
        });
        Map<UUID, KnowledgeDocument> docs = knowledgeRepository.findAllById(ids).stream()
                .filter(d -> LISTED.contains(d.getStatus()))
                .collect(Collectors.toMap(KnowledgeDocument::getId, d -> d));

        Set<String> seen = new HashSet<>();
        Set<UUID> linkedCode = new HashSet<>();
        List<Pair> pairs = new ArrayList<>();
        for (KnowledgeDocRelation r : relations) {
            KnowledgeDocument a = docs.get(r.getDocumentId());
            KnowledgeDocument b = docs.get(r.getRelatedDocumentId());
            if (a == null || b == null) continue;
            KnowledgeDocument code = "code".equals(a.getSource()) ? a : "code".equals(b.getSource()) ? b : null;
            KnowledgeDocument tdn = "tdn".equals(a.getSource()) ? a : "tdn".equals(b.getSource()) ? b : null;
            if (code == null || tdn == null || code == tdn) continue;
            if (mod != null && !mod.equals(code.getModuleName())) continue;
            linkedCode.add(code.getId());
            if (!seen.add(code.getId() + "|" + tdn.getId())) continue;
            pairs.add(compare(code, tdn));
        }
        pairs.sort(Comparator.comparingDouble(Pair::similarity).thenComparing(p -> p.code().externalId()));

        int diverging = (int) pairs.stream().filter(p -> "diverges".equals(p.status())).count();
        int review = (int) pairs.stream().filter(p -> "review".equals(p.status())).count();
        int aligned = pairs.size() - diverging - review;

        List<String> unlinked = knowledgeRepository.findBySourceAndStatusIn("code", LISTED).stream()
                .filter(d -> mod == null || mod.equals(d.getModuleName()))
                .filter(d -> !linkedCode.contains(d.getId()))
                .map(KnowledgeDocument::getExternalId).filter(Objects::nonNull).sorted().toList();
        return new Report(pairs.size(), diverging, review, aligned, pairs.stream().limit(max).toList(),
                unlinked.size(), unlinked.stream().limit(MAX_UNLINKED).toList());
    }

    Pair compare(KnowledgeDocument code, KnowledgeDocument tdn) {
        Tokens codeTokens = analyze(code.getContent());
        Tokens tdnTokens = analyze(tdn.getContent());
        Set<String> c = codeTokens.clean();
        Set<String> t = tdnTokens.clean();
        Set<String> shared = new TreeSet<>(c);
        shared.retainAll(t);
        Set<String> onlyCode = new TreeSet<>(c);
        onlyCode.removeAll(t);
        Set<String> onlyTdn = new TreeSet<>(t);
        onlyTdn.removeAll(c);
        reconcileRoutes(onlyCode, onlyTdn, shared);
        reconcileGlued(onlyCode, tdnTokens.glued(), shared);
        // Campo de célula do TDN que nenhum campo do código explica: existe só no TDN (token colado à descrição).
        for (String cellToken : tdnTokens.cell()) {
            boolean explained = c.stream().anyMatch(f -> !f.startsWith("/") && f.length() >= MIN_GLUED_MATCH
                    && cellToken.contains(f));
            if (!explained && cellToken.length() >= 3) {
                onlyTdn.add(cellToken);
            }
        }
        int union = shared.size() + onlyCode.size() + onlyTdn.size();
        double sim = union == 0 ? 1.0 : (double) shared.size() / union;
        return new Pair(ref(code), ref(tdn), shared.size(), Math.round(sim * 1000) / 1000.0, status(sim),
                onlyCode.stream().limit(MAX_LIST).toList(), onlyTdn.stream().limit(MAX_LIST).toList(),
                shared.stream().limit(MAX_LIST).toList(),
                onlyIn(codeTokens.informative(), tdnTokens.informative()),
                onlyIn(tdnTokens.informative(), codeTokens.informative()));
    }

    /** Itens de a que não estão em b, em ordem alfabética, no limite de MAX_LIST. */
    private static List<String> onlyIn(Set<String> a, Set<String> b) {
        return a.stream().filter(x -> !b.contains(x)).sorted().limit(MAX_LIST).toList();
    }

    /**
     * O código costuma citar a rota relativa ("/precos-fixos") e o TDN a completa ("/winthor/precos/v1/precos-fixos").
     * Rotas que só diferem pelo prefixo contam como compartilhadas: uma pontua como a outra e sai das listas
     * "só em um lado". Como toda rota começa com "/", terminar com a outra já garante o limite de segmento.
     */
    static void reconcileRoutes(Set<String> onlyCode, Set<String> onlyTdn, Set<String> shared) {
        // Mais longas primeiro: "/precos-fixos/{}" leva a sua par antes de "/precos-fixos" absorver o resto.
        List<String> routes = onlyCode.stream()
                .filter(r -> r.startsWith("/") && r.length() >= MIN_ROUTE_MATCH)
                .sorted(Comparator.comparingInt(String::length).reversed().thenComparing(Comparator.naturalOrder()))
                .toList();
        for (String r : routes) {
            List<String> hits = onlyTdn.stream()
                    .filter(s -> s.startsWith("/") && s.length() >= MIN_ROUTE_MATCH && routeMatches(r, s)).toList();
            if (hits.isEmpty()) {
                continue;
            }
            onlyCode.remove(r);
            hits.forEach(onlyTdn::remove);
            String longest = r;
            for (String h : hits) {
                if (h.length() > longest.length()) {
                    longest = h;
                }
            }
            shared.add(longest);
        }
    }

    /** Uma rota termina com a outra ou a contém como segmento inteiro ("/regiao" em "/x/regiao/consultar"). */
    static boolean routeMatches(String a, String b) {
        return b.endsWith(a) || b.contains(a + "/") || a.endsWith(b) || a.contains(b + "/");
    }

    /** Menor campo do código que pode ser reconhecido dentro de uma coluna colada do TDN ("clientid"; "id" não). */
    static final int MIN_GLUED_MATCH = 5;

    /**
     * O TDN exporta colunas coladas ("clientIdPcprecoprom" = campo clientId + tabela). O token colado não é
     * comparável, mas diz que o campo existe no TDN: campo só-do-código que aparece dentro de um token colado
     * conta como compartilhado. Campos curtos (< MIN_GLUED_MATCH) não casam: "id" estaria em tudo.
     */
    static void reconcileGlued(Set<String> onlyCode, Set<String> tdnGlued, Set<String> shared) {
        for (String c : new ArrayList<>(onlyCode)) {
            if (c.startsWith("/") || c.length() < MIN_GLUED_MATCH) {
                continue;
            }
            if (tdnGlued.stream().anyMatch(g -> g.contains(c))) {
                onlyCode.remove(c);
                shared.add(c);
            }
        }
    }

    /**
     * Token que parece colunas de tabela coladas: longo demais, corcovas demais, com tipo de coluna em português
     * (inteiro, texto...) no meio, ou terminado em "pc" + nome de tabela.
     */
    static boolean isGlued(String raw) {
        String lower = raw.toLowerCase();
        if (raw.length() > MAX_TOKEN || raw.chars().filter(Character::isUpperCase).count() > MAX_HUMPS) {
            return true;
        }
        if (lower.length() >= GLUED_MIN_LENGTH && TYPE_WORDS.stream().anyMatch(lower::contains)) {
            return true;
        }
        if (lower.length() >= GLUED_MIN_LENGTH && !lower.contains("_") && TABLE_SUFFIX.matcher(lower).matches()) {
            return true;
        }
        String[] parts = CAMEL_HUMPS.split(raw);
        if (parts.length >= 3) {
            for (String part : parts) {
                String p = part.toLowerCase();
                if (TYPE_WORDS.stream().anyMatch(p::startsWith)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Ruído que não vale comparar: campos genéricos do envelope, máscaras de data, nomes de método e tokens que
     * parecem colunas de tabela coladas (ver isGlued).
     */
    static boolean isNoise(String raw, boolean camel) {
        String lower = raw.toLowerCase();
        if (DISCARD_FIELDS.contains(lower) || DISCARD_FIELDS.contains(lower.replace("_", ""))) {
            return true;
        }
        if (DATE_FORMAT.matcher(lower).matches() || isGlued(raw)) {
            return true;
        }
        return camel && METHOD_NAME.matcher(raw).matches();
    }

    static String status(double similarity) {
        return similarity >= ALIGNED_MIN ? "aligned" : similarity >= REVIEW_MIN ? "review" : "diverges";
    }

    /**
     * Identificadores do texto que valem comparar com o outro lado: rotas (parâmetros viram {}), campos
     * lowerCamel e snake_case, e termos em crase com forma de identificador. Normalizados em minúsculas.
     */
    static Set<String> identifiers(String text) {
        return analyze(text).clean();
    }

    /**
     * clean: identificadores comparáveis (nível real). glued: tokens de colunas coladas, só usados para reconhecer
     * campos. cell: campos de célula de tabela do TDN. informative: campos de envelope/paginação/erro (nível
     * informativo: fora da similaridade, mas listados).
     */
    record Tokens(Set<String> clean, Set<String> glued, Set<String> cell, Set<String> informative) {
    }

    static Tokens analyze(String text) {
        Set<String> out = new TreeSet<>();
        Set<String> glued = new TreeSet<>();
        Set<String> cell = new TreeSet<>();
        Set<String> informative = new TreeSet<>();
        if (text == null || text.isBlank()) {
            return new Tokens(out, glued, cell, informative);
        }
        String body = withoutCodeFences(text);
        // Campo de célula de tabela do TDN: vira token colado (campo + 1ª letra da descrição), usado só para
        // reconhecer campos do código; os que ninguém reconhece voltam como "só no TDN" em compare().
        Matcher cf = CELL_FIELD.matcher(body);
        while (cf.find() && cell.size() < MAX_IDENTIFIERS) {
            cell.add(cf.group(1).toLowerCase());
        }
        glued.addAll(cell);
        Matcher r = ROUTE.matcher(body);
        while (r.find() && out.size() < MAX_IDENTIFIERS) {
            addRoute(out, r.group());
        }
        // Rotas também valem dentro de blocos cercados (tabelas e mapeamentos vêm assim nos docs), mas só as com
        // 2+ segmentos: em Java/XML/SQL uma barra solta seguida de palavra é divisão ou tag, não endpoint.
        Matcher fr = ROUTE.matcher(fencedCode(text));
        while (fr.find() && out.size() < MAX_IDENTIFIERS) {
            if (fr.group().indexOf('/', 1) > 0) {
                addRoute(out, fr.group());
            }
        }
        Matcher b = BACKTICK.matcher(body);
        while (b.find() && out.size() < MAX_IDENTIFIERS) {
            String token = b.group(1).trim();
            if (token.startsWith("/")) {
                addRoute(out, token);
            } else if (isFieldLike(token)) {
                classify(token, false, out, glued, cell, informative);
            }
        }
        Matcher c = CAMEL.matcher(body);
        while (c.find() && out.size() < MAX_IDENTIFIERS) {
            String token = c.group();
            if (token.length() >= 4 && !BEAN_SUFFIX.matcher(token).matches()) {
                classify(token, true, out, glued, cell, informative);
            }
        }
        Matcher s = SNAKE.matcher(body);
        while (s.find() && out.size() < MAX_IDENTIFIERS) {
            classify(s.group(), false, out, glued, cell, informative);
        }
        return new Tokens(out, glued, cell, informative);
    }

    /** Campo de envelope/paginação/erro padrão (nível informativo). */
    static boolean isEnvelope(String token) {
        String lower = token.toLowerCase();
        return ENVELOPE_FIELDS.contains(lower) || ENVELOPE_FIELDS.contains(lower.replace("_", ""));
    }

    private static void classify(String token, boolean camel, Set<String> clean, Set<String> glued, Set<String> cell,
                                 Set<String> informative) {
        // O mesmo trecho colado de uma célula de tabela do TDN também casa o padrão de camelCase: é um token só,
        // campo + descrição, e não um identificador comparável. Fica só como colado (compare() trata os órfãos).
        if (cell.contains(token.toLowerCase())) {
            glued.add(token.toLowerCase());
        } else if (isGlued(token)) {
            glued.add(token.toLowerCase());
        } else if (isEnvelope(token)) {
            informative.add(token.toLowerCase());
        } else if (!isNoise(token, camel)) {
            clean.add(token.toLowerCase());
        }
    }

    /** Conteúdo dos blocos cercados que não são JSON (os de JSON já entram no texto normal). */
    static String fencedCode(String text) {
        Matcher m = FENCE.matcher(text);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            if (!"json".equalsIgnoreCase(m.group(1))) {
                sb.append(m.group(2)).append(' ');
            }
        }
        return sb.toString();
    }

    /**
     * Termo em crase que parece campo ou coluna: identificador simples que não começa com maiúscula (classes e
     * anotações ficam de fora) ou snake_case que não seja constante em caixa alta.
     */
    static boolean isFieldLike(String token) {
        if (token.length() < 3 || token.length() > 60 || !BACKTICK_IDENT.matcher(token).matches()) {
            return false;
        }
        if (!Character.isUpperCase(token.charAt(0))) {
            return true;
        }
        return token.contains("_") && !token.equals(token.toUpperCase());
    }

    /** Remove blocos cercados (Java, SQL, XML, shell...), exceto os de JSON, que trazem campos de contrato. */
    static String withoutCodeFences(String text) {
        Matcher m = FENCE.matcher(text);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            m.appendReplacement(sb, Matcher.quoteReplacement("json".equalsIgnoreCase(m.group(1)) ? m.group(2) : " "));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private static void addRoute(Set<String> out, String raw) {
        if (out.size() >= MAX_IDENTIFIERS) {
            return;
        }
        String s = PATH_PARAM.matcher(raw).replaceAll("{}").replaceAll("[.:]+$", "");
        if (s.length() < 3 || s.length() > 120 || isFilePath(s) || IGNORED_ROUTES.contains(s.toLowerCase())) {
            return;
        }
        out.add(s.toLowerCase());
    }

    /** Caminho de arquivo/pacote (src/main/java/..., Foo.java), não rota HTTP. */
    static boolean isFilePath(String s) {
        String l = s.toLowerCase();
        return FILE_EXT.matcher(l).matches() || l.contains("/src/") || l.contains("/java/")
                || l.contains("/resources/") || l.startsWith("/src") || l.startsWith("/main/") || l.startsWith("/com/")
                || l.startsWith("/br/") || l.startsWith("/org/");
    }

    private static DocRef ref(KnowledgeDocument d) {
        return new DocRef(d.getId().toString(), d.getExternalId(), d.getTitle(), d.getSourceUrl(), d.getDocVersion(),
                d.getModuleName());
    }
}

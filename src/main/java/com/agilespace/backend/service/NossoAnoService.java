package com.agilespace.backend.service;

import com.agilespace.backend.domain.Notification;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/**
 * "Nosso (ano)": a squad monta a história do ano, a liderança escolhe o que entra e compartilha no Mural da Virada, que
 * todas as squads veem. Não há ranking: o mural vai em ordem alfabética e nenhuma resposta traz reações por squad.
 * Quem pode o quê é decidido no controller; aqui ficam as regras do período e do conteúdo.
 */
@Service
@RequiredArgsConstructor
public class NossoAnoService {

    static final String DEDUPE = "NOSSO_ANO:";
    static final int PRIMEIRO_ANO = 2025;
    static final Set<String> CARTOES = Set.of("abertura", "entregamos", "decidimos", "aprendemos", "obrigado", "desejo");
    static final List<String> TIPOS_FRASE = List.of("MOMENTO", "OBRIGADO", "DESEJO");
    static final Set<String> REACOES = Set.of("COMEMORAR", "AMEI");
    static final int MAX_FRASE = 140, MAX_TEXTO = 160, MAX_RECADO = 200, MAX_RECADOS_POR_PESSOA = 5, MAX_FRASES_NA_HISTORIA = 6;

    private final JdbcTemplate jdbc;
    private final NossoAnoNumerosService numerosService;
    private final NotificationService notificationService;
    private final SquadChatService squadChatService;

    /** Endereço do portal para o link no Google Chat. Vazio = a mensagem sai sem link. */
    @Value("${app.public-url:}")
    private String publicUrl;

    public record Frase(String id, String tipo, String texto, String autor, boolean escolhida, boolean minha) {}

    public record Recado(String id, String texto, String autor, String squad, boolean podeApagar) {}

    /**
     * {@code numeros} já vem sem os cartões escondidos para quem não monta a história. {@code desejoAnterior} é o desejo
     * que a squad deixou no ano passado e só vai para quem é dela.
     */
    public record Historia(String squadId, String nome, int ano, boolean compartilhada, boolean daSquad, boolean podeMontar,
                           boolean aberto, List<String> ocultos, String destaques, String desejo, String desejoAnterior,
                           NossoAnoNumerosService.Numeros numeros, List<Frase> frases, List<Recado> recados, List<String> minhasReacoes) {}

    public record NoMural(String squadId, String nome, String desejo, List<String> minhasReacoes, List<Recado> recados) {}

    /** {@code estrelas}: total de reações somando todas as squads; por squad, nunca. */
    public record Mural(int ano, boolean aberto, LocalDate ate, long estrelas, List<NoMural> historias) {}

    public record Montagem(List<String> ocultos, String destaques, String desejo, List<String> escolhidas) {}

    public enum NoChat { ENVIADO, SEM_CHAT, FALHOU }

    private record Linha(String id, String ocultos, String destaques, String desejo, LocalDateTime compartilhadaEm) {}

    // ---------------------------------------------------------------------------------------------- período

    static LocalDate hoje() {
        return LocalDate.now(RetrospectivaDoAnoAvisoService.ZONE);
    }

    /** Escrever só de 1/12 a 15/1. Depois disso a história e o mural continuam lá, só para ver. */
    static boolean aberto(int ano, LocalDate dia) {
        return !dia.isBefore(LocalDate.of(ano, 12, 1)) && !dia.isAfter(ate(ano));
    }

    static LocalDate ate(int ano) {
        return LocalDate.of(ano + 1, 1, 15);
    }

    static void exigirAno(int ano) {
        if (ano < PRIMEIRO_ANO || ano > hoje().getYear()) throw erro(HttpStatus.BAD_REQUEST, "Ano inválido.");
    }

    private static void exigirAberto(int ano) {
        exigirAno(ano);
        if (!aberto(ano, hoje())) throw erro(HttpStatus.CONFLICT, "O Nosso " + ano + " já encerrou. Dá para ver, mas não para mudar.");
    }

    // ---------------------------------------------------------------------------------------------- leitura

    @Transactional(readOnly = true)
    public Historia historia(String squad, int ano, String userId, boolean daSquad, boolean podeMontar) {
        exigirAno(ano);
        String id = canonica(squad);
        String nome = nomeDaSquad(id);
        Linha h = linha(id, ano);
        boolean compartilhada = h != null && h.compartilhadaEm() != null;
        if (!daSquad && !compartilhada) throw erro(HttpStatus.FORBIDDEN, "A squad ainda não compartilhou esta história.");

        List<String> ocultos = h == null ? List.of() : lista(h.ocultos());
        NossoAnoNumerosService.Numeros n = numerosService.numeros(id, ano);
        if (!podeMontar) n = semOsOcultos(n, ocultos);
        List<Frase> frases = jdbc.query("""
                        SELECT f.id, f.tipo, f.texto, f.escolhida, f.user_id, u.name FROM nosso_ano_frase f LEFT JOIN users u ON u.id = f.user_id
                         WHERE f.squad_id = ? AND f.ano = ? ORDER BY f.atualizada_em, f.id""",
                (rs, i) -> new Frase(rs.getString("id"), rs.getString("tipo"), rs.getString("texto"), primeiroNome(rs.getString("name")),
                        rs.getBoolean("escolhida"), userId.equals(rs.getString("user_id"))), id, ano).stream()
                .filter(f -> podeMontar || (daSquad && f.minha()) || (f.escolhida() && !ocultos.contains("DESEJO".equals(f.tipo()) ? "desejo" : "obrigado"))).toList();
        String anterior = !daSquad ? null : jdbc.queryForList("SELECT desejo FROM nosso_ano_historia WHERE squad_id = ? AND ano = ?",
                String.class, id, ano - 1).stream().findFirst().orElse(null);
        return new Historia(id, nome, ano, compartilhada, daSquad, podeMontar, aberto(ano, hoje()), ocultos,
                h == null || (!podeMontar && ocultos.contains("entregamos")) ? null : h.destaques(),
                h == null || (!podeMontar && ocultos.contains("desejo")) ? null : h.desejo(), anterior, n, frases,
                compartilhada ? recados(h.id(), userId, podeMontar) : List.of(), compartilhada ? minhas(h.id(), userId) : List.of());
    }

    @Transactional(readOnly = true)
    public Mural mural(int ano, String userId) {
        exigirAno(ano);
        List<NoMural> historias = jdbc.query("""
                        SELECT h.id, h.squad_id, h.ocultos, h.desejo, coalesce(p.name, s.name, h.squad_id) AS nome
                          FROM nosso_ano_historia h
                          LEFT JOIN projects p ON upper(p.id) = h.squad_id LEFT JOIN squads s ON upper(s.id) = h.squad_id
                         WHERE h.ano = ? AND h.compartilhada_em IS NOT NULL ORDER BY lower(coalesce(p.name, s.name, h.squad_id)), h.squad_id""",
                (rs, i) -> new NoMural(rs.getString("squad_id"), rs.getString("nome"),
                        lista(rs.getString("ocultos")).contains("desejo") ? null : rs.getString("desejo"),
                        minhas(rs.getString("id"), userId), recados(rs.getString("id"), userId, false)), ano);
        Long estrelas = jdbc.queryForObject("""
                SELECT count(*) FROM nosso_ano_reacao r JOIN nosso_ano_historia h ON h.id = r.historia_id
                 WHERE h.ano = ? AND h.compartilhada_em IS NOT NULL""", Long.class, ano);
        return new Mural(ano, aberto(ano, hoje()), ate(ano), estrelas == null ? 0 : estrelas, historias);
    }

    /** Quem não monta a história não recebe o dado do cartão escondido, nem pela resposta da API. */
    static NossoAnoNumerosService.Numeros semOsOcultos(NossoAnoNumerosService.Numeros n, Collection<String> ocultos) {
        boolean e = ocultos.contains("entregamos"), d = ocultos.contains("decidimos"), a = ocultos.contains("aprendemos");
        return new NossoAnoNumerosService.Numeros(n.pessoas(), n.siglas(), e ? 0 : n.entregues(), e ? null : n.entreguesDesde(),
                d ? 0 : n.estimadas(), d ? 0 : n.consensos(), a ? 0 : n.retros(), a ? null : n.cartaoMaisVotado(), n.ideias());
    }

    // ---------------------------------------------------------------------------------------------- montagem

    @Transactional
    public void montar(String squad, int ano, Montagem m) {
        exigirAberto(ano);
        if (m == null) throw erro(HttpStatus.BAD_REQUEST, "Informe a montagem.");
        Set<String> ocultos = new LinkedHashSet<>(m.ocultos() == null ? List.of() : m.ocultos());
        if (!CARTOES.containsAll(ocultos)) throw erro(HttpStatus.BAD_REQUEST, "Cartão desconhecido.");
        Set<String> escolhidas = new LinkedHashSet<>(m.escolhidas() == null ? List.of() : m.escolhidas());
        if (escolhidas.size() > MAX_FRASES_NA_HISTORIA) throw erro(HttpStatus.BAD_REQUEST, "Escolha até " + MAX_FRASES_NA_HISTORIA + " frases.");
        String id = canonica(squad);
        String historia = garantir(id, ano);
        jdbc.update("UPDATE nosso_ano_historia SET ocultos = ?, destaques = ?, desejo = ?, atualizada_em = ? WHERE id = ?",
                String.join(",", ocultos), texto(m.destaques(), MAX_TEXTO, false), texto(m.desejo(), MAX_TEXTO, false), agora(), historia);
        jdbc.update("UPDATE nosso_ano_frase SET escolhida = FALSE WHERE squad_id = ? AND ano = ?", id, ano);
        for (String f : escolhidas) {
            jdbc.update("UPDATE nosso_ano_frase SET escolhida = TRUE WHERE id = ? AND squad_id = ? AND ano = ?", f, id, ano);
        }
    }

    /**
     * Põe a história no mural. O convite (sino da squad e Google Chat dela) sai só na primeira vez: tirar e pôr de volta
     * não incomoda o time de novo. Devolve true quando é a primeira; o Chat vai depois, fora da transação.
     */
    @Transactional
    public boolean compartilhar(String squad, int ano, String userId) {
        exigirAberto(ano);
        String id = canonica(squad);
        String nome = nomeDaSquad(id);
        String historia = garantir(id, ano);
        int mudou = jdbc.update("UPDATE nosso_ano_historia SET compartilhada_em = ?, compartilhada_por = ? WHERE id = ? AND compartilhada_em IS NULL",
                agora(), userId, historia);
        if (mudou == 0 || jdbc.update("UPDATE nosso_ano_historia SET convite_em = ? WHERE id = ? AND convite_em IS NULL", agora(), historia) == 0) return false;
        List<String> time = jdbc.queryForList("""
                SELECT user_id FROM project_member_roles WHERE upper(project_id) IN (?, ?) AND user_id IS NOT NULL
                UNION SELECT claimed_by_uid FROM squad_members WHERE upper(squad_id) IN (?, ?) AND claimed_by_uid IS NOT NULL""",
                String.class, id, NossoAnoNumerosService.alias(id), id, NossoAnoNumerosService.alias(id));
        notificationService.notifyUsers(time, new NotificationService.Draft(Notification.REMINDER, "Nosso " + ano + " está no mural",
                "A história da squad " + nome + " já pode ser vista por todas as squads.", link(id, ano), userId, id,
                DEDUPE + ano + ":" + id), UserSignalService.NOTIFICATION);
        return true;
    }

    @Transactional
    public void tirarDoMural(String squad, int ano) {
        exigirAberto(ano);
        jdbc.update("UPDATE nosso_ano_historia SET compartilhada_em = NULL, compartilhada_por = NULL WHERE squad_id = ? AND ano = ?", canonica(squad), ano);
    }

    /** Mensagem com o link no Google Chat da squad (o webhook não leva imagem). */
    public NoChat mandarNoChat(String squad, int ano) {
        exigirAberto(ano);
        String id = canonica(squad);
        Linha h = linha(id, ano);
        if (h == null || h.compartilhadaEm() == null) throw erro(HttpStatus.CONFLICT, "Compartilhe a história no mural primeiro.");
        return switch (squadChatService.postNow(squad, textoDoChat(nomeDaSquad(id), id, ano, publicUrl))) {
            case SENT -> NoChat.ENVIADO;
            case NOT_CONFIGURED -> NoChat.SEM_CHAT;
            case FAILED -> NoChat.FALHOU;
        };
    }

    static String link(String squadId, int ano) {
        return "/nosso-ano?ano=" + ano + "&squad=" + java.net.URLEncoder.encode(squadId, java.nio.charset.StandardCharsets.UTF_8);
    }

    static String textoDoChat(String nome, String squadId, int ano, String publicUrl) {
        // <, > e | formam link no Google Chat; no nome da squad eles sairiam da mensagem.
        String texto = "Nosso " + ano + ": a história da squad " + nome.replaceAll("[<>|*_~`]", "") + " está no Mural da Virada.";
        if (publicUrl == null || publicUrl.isBlank()) return texto;
        return texto + "\n<" + publicUrl.trim().replaceAll("/+$", "") + link(squadId, ano) + "|Ver a história>";
    }

    // ---------------------------------------------------------------------------------------------- frases, reações e recados

    /** Texto vazio apaga a frase. Texto mudado volta a "não escolhida": a liderança aprova o que vai para as outras squads. */
    @Transactional
    public void minhaFrase(String squad, int ano, String userId, String tipo, String conteudo) {
        exigirAberto(ano);
        if (!TIPOS_FRASE.contains(tipo)) throw erro(HttpStatus.BAD_REQUEST, "Tipo de frase desconhecido.");
        String id = canonica(squad);
        nomeDaSquad(id);
        String t = texto(conteudo, MAX_FRASE, false);
        if (t == null) {
            jdbc.update("DELETE FROM nosso_ano_frase WHERE squad_id = ? AND ano = ? AND user_id = ? AND tipo = ?", id, ano, userId, tipo);
            return;
        }
        jdbc.update("""
                INSERT INTO nosso_ano_frase (id, squad_id, ano, user_id, tipo, texto, escolhida, atualizada_em) VALUES (?, ?, ?, ?, ?, ?, FALSE, ?)
                ON CONFLICT (squad_id, ano, user_id, tipo) DO UPDATE SET texto = excluded.texto, atualizada_em = excluded.atualizada_em,
                    escolhida = nosso_ano_frase.escolhida AND nosso_ano_frase.texto = excluded.texto""",
                UUID.randomUUID().toString(), id, ano, userId, tipo, t, agora());
    }

    @Transactional
    public void reagir(String squad, int ano, String userId, String tipo, boolean ligar) {
        exigirAberto(ano);
        if (!REACOES.contains(tipo)) throw erro(HttpStatus.BAD_REQUEST, "Reação desconhecida.");
        String historia = noMural(squad, ano);
        if (ligar) {
            jdbc.update("INSERT INTO nosso_ano_reacao (historia_id, user_id, tipo, criada_em) VALUES (?, ?, ?, ?) ON CONFLICT DO NOTHING",
                    historia, userId, tipo, agora());
        } else {
            jdbc.update("DELETE FROM nosso_ano_reacao WHERE historia_id = ? AND user_id = ? AND tipo = ?", historia, userId, tipo);
        }
    }

    @Transactional
    public void deixarRecado(String squad, int ano, String userId, String conteudo) {
        exigirAberto(ano);
        String historia = noMural(squad, ano);
        String t = texto(conteudo, MAX_RECADO, true);
        Long meus = jdbc.queryForObject("SELECT count(*) FROM nosso_ano_recado WHERE historia_id = ? AND user_id = ?", Long.class, historia, userId);
        if (meus != null && meus >= MAX_RECADOS_POR_PESSOA) {
            throw erro(HttpStatus.CONFLICT, "Você já deixou " + MAX_RECADOS_POR_PESSOA + " recados para esta squad.");
        }
        jdbc.update("INSERT INTO nosso_ano_recado (id, historia_id, user_id, texto, criado_em) VALUES (?, ?, ?, ?, ?)",
                UUID.randomUUID().toString(), historia, userId, t, agora());
    }

    /** Quem escreveu apaga o seu; quem monta a história (ou administra o portal) apaga qualquer um dela. Vale também depois do prazo. */
    @Transactional
    public void apagarRecado(String squad, int ano, String recadoId, String userId, boolean podeMontar) {
        exigirAno(ano);
        int n = jdbc.update("""
                DELETE FROM nosso_ano_recado WHERE id = ? AND (user_id = ? OR ?)
                   AND historia_id = (SELECT id FROM nosso_ano_historia WHERE squad_id = ? AND ano = ?)""",
                recadoId, userId, podeMontar, canonica(squad), ano);
        if (n == 0) throw erro(HttpStatus.NOT_FOUND, "Recado não encontrado.");
    }

    // ---------------------------------------------------------------------------------------------- apoio

    private Linha linha(String id, int ano) {
        return jdbc.query("SELECT id, ocultos, destaques, desejo, compartilhada_em FROM nosso_ano_historia WHERE squad_id = ? AND ano = ?",
                (rs, i) -> {
                    Timestamp t = rs.getTimestamp("compartilhada_em");
                    return new Linha(rs.getString("id"), rs.getString("ocultos"), rs.getString("destaques"), rs.getString("desejo"),
                            t == null ? null : t.toLocalDateTime());
                }, id, ano).stream().findFirst().orElse(null);
    }

    private String garantir(String id, int ano) {
        nomeDaSquad(id);
        jdbc.update("INSERT INTO nosso_ano_historia (id, squad_id, ano, atualizada_em) VALUES (?, ?, ?, ?) ON CONFLICT (squad_id, ano) DO NOTHING",
                UUID.randomUUID().toString(), id, ano, agora());
        return linha(id, ano).id();
    }

    private String noMural(String squad, int ano) {
        Linha h = linha(canonica(squad), ano);
        if (h == null || h.compartilhadaEm() == null) throw erro(HttpStatus.NOT_FOUND, "Esta história não está no mural.");
        return h.id();
    }

    private List<String> minhas(String historiaId, String userId) {
        return jdbc.queryForList("SELECT tipo FROM nosso_ano_reacao WHERE historia_id = ? AND user_id = ? ORDER BY tipo", String.class, historiaId, userId);
    }

    private List<Recado> recados(String historiaId, String userId, boolean podeMontar) {
        return jdbc.query("""
                        SELECT r.id, r.texto, r.user_id, u.name, coalesce(p.name, u.default_project_id) AS squad
                          FROM nosso_ano_recado r LEFT JOIN users u ON u.id = r.user_id LEFT JOIN projects p ON upper(p.id) = upper(u.default_project_id)
                         WHERE r.historia_id = ? ORDER BY r.criado_em, r.id LIMIT 200""",
                (rs, i) -> new Recado(rs.getString("id"), rs.getString("texto"), primeiroNome(rs.getString("name")), rs.getString("squad"),
                        podeMontar || userId.equals(rs.getString("user_id"))), historiaId);
    }

    /** Nome da squad; 404 se ela não existe (a chave vem da URL). */
    private String nomeDaSquad(String id) {
        return jdbc.queryForList("""
                SELECT name FROM (SELECT name, 1 AS o FROM projects WHERE upper(id) IN (?, ?)
                                  UNION ALL SELECT name, 2 FROM squads WHERE upper(id) IN (?, ?)) x ORDER BY o LIMIT 1""",
                String.class, id, NossoAnoNumerosService.alias(id), id, NossoAnoNumerosService.alias(id)).stream().findFirst()
                .orElseThrow(() -> erro(HttpStatus.NOT_FOUND, "Squad não encontrada."));
    }

    /** Chave gravada: maiúsculas e sem o alias, para a mesma squad não ter duas histórias. */
    static String canonica(String squad) {
        String s = squad == null ? "" : squad.trim().toUpperCase(Locale.ROOT);
        return "MISSI".equals(s) ? "DDWMISSI" : s;
    }

    static String primeiroNome(String nome) {
        String n = nome == null ? "" : nome.trim();
        return n.isEmpty() ? "Alguém do time" : n.split("\\s+")[0];
    }

    private static List<String> lista(String csv) {
        return csv == null || csv.isBlank() ? List.of() : List.of(csv.split(","));
    }

    private static String texto(String v, int max, boolean obrigatorio) {
        String t = v == null ? "" : v.replaceAll("\\s+", " ").trim();
        if (t.isEmpty()) {
            if (obrigatorio) throw erro(HttpStatus.BAD_REQUEST, "Escreva o texto.");
            return null;
        }
        if (t.length() > max) throw erro(HttpStatus.BAD_REQUEST, "O texto passa do limite de " + max + " letras.");
        return t;
    }

    private static Timestamp agora() {
        return Timestamp.valueOf(LocalDateTime.now());
    }

    private static ResponseStatusException erro(HttpStatus s, String msg) {
        return new ResponseStatusException(s, msg);
    }
}

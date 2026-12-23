package com.agilespace.backend.service;

import com.agilespace.backend.domain.DiscrepanciaAvisoPessoal;
import com.agilespace.backend.domain.Notification;
import com.agilespace.backend.domain.Squad;
import com.agilespace.backend.repository.DiscrepanciaAvisoPessoalRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Aviso de discrepancias POR PESSOA: cada membro da squad escolhe, no proprio sino, o que quer receber, com que
 * frequencia e a que horas. O dev/QA recebe so os itens atribuidos a ele ({@code MEUS}); a lideranca pode escolher
 * o panorama da squad ({@code SQUAD}). Comeca desligado para todos: ninguem recebe cobranca sem ter pedido.
 *
 * <p>So sino (nada de Google Chat: o Chat da squad e um espaco coletivo e exporia os itens de uma pessoa ao time).
 * A mensagem leva a contagem por tipo e ate {@value #MAX_CHAVES} chaves; nunca horas lancadas nem nomes de colegas.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class DiscrepanciaAvisoPessoalService {

    public static final String MEUS = "MEUS";
    public static final String SQUAD = "SQUAD";
    static final int MAX_CHAVES = 3;
    static final String MSG_SEM_JIRA = "Conecte o seu Jira em Meu perfil › Jira para receber o aviso dos seus itens.";
    static final String MSG_SEM_VINCULO = "Você não tem vínculo com esta squad, por isso não há aviso dela para você.";
    static final String MSG_PANORAMA = "O panorama da squad é só para a liderança desta squad.";

    private final DiscrepanciaAvisoPessoalRepository repository;
    private final SquadAccessService accessService;
    private final SquadService squadService;
    private final SquadDiscrepanciasService discrepanciasService;
    private final NotificationService notificationService;
    private final UserChatService userChatService;
    private final JiraIdentityService jiraIdentityService;

    // ---------------------------------------------------------------- contrato

    public record Aviso(boolean ativo, String escopo, String frequencia, List<Integer> diasSemana, String hora, List<String> tipos,
                        boolean podeEscopoSquad, boolean contaJiraCadastrada, String ultimoEnvioEm, String proximoEnvioEm) {}

    public record AvisoRequest(Boolean ativo, String escopo, String frequencia, List<Integer> diasSemana, String hora, List<String> tipos) {}

    // ---------------------------------------------------------------- endpoints

    public Aviso get(String squadId, String userId, String role) {
        requireMembro(squadId, userId, role);
        DiscrepanciaAvisoPessoal p = repository.findBySquadIdAndUserId(squadId, userId).orElseGet(() -> padrao(squadId, userId));
        return toAviso(p, squadId, userId, role, ZonedDateTime.now(DiscrepanciaAvisoService.ZONE));
    }

    public Aviso salvar(String squadId, String userId, String role, AvisoRequest req) {
        return salvar(squadId, userId, role, req, ZonedDateTime.now(DiscrepanciaAvisoService.ZONE));
    }

    Aviso salvar(String squadId, String userId, String role, AvisoRequest req, ZonedDateTime now) {
        requireMembro(squadId, userId, role);
        if (req == null) throw bad("Informe as suas preferências de aviso.");
        DiscrepanciaAvisoPessoal p = repository.findBySquadIdAndUserId(squadId, userId).orElseGet(() -> padrao(squadId, userId));
        boolean lideranca = accessService.hasLeadershipLink(userId, squadId);

        boolean ativo = req.ativo() != null ? req.ativo() : p.isAtivo();

        String escopo = req.escopo() == null ? p.getEscopo() : req.escopo().trim().toUpperCase();
        if (!escopo.equals(MEUS) && !escopo.equals(SQUAD)) throw bad("Escopo inválido: use MEUS ou SQUAD.");
        if (escopo.equals(SQUAD) && !lideranca) throw new ResponseStatusException(HttpStatus.FORBIDDEN, MSG_PANORAMA);

        String freq = req.frequencia() == null ? p.getFrequencia() : req.frequencia().trim().toUpperCase();
        if (!freq.equals("DIARIA") && !freq.equals("SEMANAL")) throw bad("Frequência inválida: use DIARIA ou SEMANAL.");

        List<Integer> dias = DiscrepanciaAvisoService.parseDias(p.getDiasSemana());
        if (freq.equals("SEMANAL")) {
            if (req.diasSemana() != null) dias = DiscrepanciaAvisoService.validarDias(req.diasSemana());
            if (dias.isEmpty()) throw bad("Escolha ao menos um dia da semana (segunda a sexta).");
        }

        String hora = req.hora() == null ? p.getHora() : DiscrepanciaAvisoService.validarHora(req.hora());

        List<String> tipos = req.tipos() == null ? DiscrepanciaAvisoService.parseTipos(p.getTipos())
                : DiscrepanciaAvisoService.validarTipos(req.tipos());
        // Itens sem responsavel nao sao de ninguem: no escopo "meus" esse tipo nao se aplica.
        if (escopo.equals(MEUS)) {
            tipos = new ArrayList<>(tipos);
            tipos.remove(SquadDiscrepanciasService.SEM_RESPONSAVEL);
            if (tipos.isEmpty()) throw bad("Escolha ao menos um tipo que se aplique aos seus itens.");
        }

        if (ativo && escopo.equals(MEUS) && jiraDe(userId, squadId) == null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, MSG_SEM_JIRA);
        }

        p.setAtivo(ativo);
        p.setEscopo(escopo);
        p.setFrequencia(freq);
        p.setDiasSemana(DiscrepanciaAvisoService.joinInts(dias));
        p.setHora(hora);
        p.setTipos(String.join(",", tipos));
        p.setConfiguradoEm(now.toLocalDateTime());
        // Ligou depois do horario de hoje: comeca na proxima janela, sem disparar de imediato.
        if (ativo && isDiaAgendado(p, now.toLocalDate()) && !now.toLocalTime().isBefore(LocalTime.parse(hora))) {
            p.setUltimoDiaProcessado(now.toLocalDate());
        }
        repository.save(p);
        return toAviso(p, squadId, userId, role, now);
    }

    // ---------------------------------------------------------------- agendador

    /** Avalia todas as preferencias ligadas. Falha em uma pessoa nao derruba as outras. Devolve quantas processou. */
    public int rodar(ZonedDateTime now) {
        int n = 0;
        for (DiscrepanciaAvisoPessoal p : repository.findByAtivoTrue()) {
            if (!isDevido(p, now)) continue;
            try {
                processar(p, now);
                n++;
            } catch (Exception e) {
                log.error("[discrepancias-aviso-pessoal] squad {}: falhou: {}", p.getSquadId(), e.getClass().getSimpleName());
            }
        }
        return n;
    }

    static boolean isDevido(DiscrepanciaAvisoPessoal p, ZonedDateTime now) {
        if (!p.isAtivo()) return false;
        LocalDate today = now.toLocalDate();
        if (!isDiaAgendado(p, today)) return false;
        if (now.toLocalTime().isBefore(DiscrepanciaAvisoService.parseHoraOuPadrao(p.getHora()))) return false;
        return !today.equals(p.getUltimoDiaProcessado());
    }

    static boolean isDiaAgendado(DiscrepanciaAvisoPessoal p, LocalDate day) {
        if (!JiraHoursDigestService.isBusinessDay(day)) return false;
        if ("SEMANAL".equals(p.getFrequencia())) {
            return DiscrepanciaAvisoService.parseDias(p.getDiasSemana()).contains(day.getDayOfWeek().getValue());
        }
        return true;
    }

    /** Feriado cadastrado pela squad: hoje não sai aviso (sai no próximo dia agendado). */
    private boolean feriado(String squadId, LocalDate day) {
        return calendarService != null && calendarService.forSquad(squadId, day, day).isHoliday(day);
    }

    /** Opcional: montagem manual (testes) roda sem calendário. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private SquadCalendarService calendarService;

    void processar(DiscrepanciaAvisoPessoal p, ZonedDateTime now) {
        LocalDate today = now.toLocalDate();
        Squad squad = squadService.getSquad(p.getSquadId()).orElse(null);
        if (squad == null) {
            fechar(p, today, false, "Squad não encontrada.", now);
            return;
        }
        if (feriado(p.getSquadId(), today)) {
            fechar(p, today, false, "Feriado da squad: nada enviado.", now);
            return;
        }
        // A pessoa saiu da squad (ou perdeu a lideranca do panorama): nao avisa mais, sem erro.
        if (!accessService.hasMembershipLink(p.getUserId(), p.getSquadId())) {
            fechar(p, today, false, "Pessoa sem vínculo com a squad: nada enviado.", now);
            return;
        }
        List<String> tipos = DiscrepanciaAvisoService.parseTipos(p.getTipos());
        SquadDiscrepanciasService.Resultado r = discrepanciasService.resumoParaAviso(squad, today);
        boolean meus = MEUS.equals(p.getEscopo());
        if (meus) {
            String jira = jiraDe(p.getUserId(), p.getSquadId());
            if (jira == null) {
                fechar(p, today, false, "Conta do Jira não cadastrada: nada enviado.", now);
                return;
            }
            r = soDe(r, jira);
        } else if (!accessService.hasLeadershipLink(p.getUserId(), p.getSquadId())) {
            fechar(p, today, false, "Panorama da squad é só da liderança: nada enviado.", now);
            return;
        }
        if (DiscrepanciaAvisoService.contar(r, tipos) == 0) {
            fechar(p, today, false, "Sem discrepâncias: nada enviado.", now);
            return;
        }
        Set<String> enviados = notificationService.notifyUsers(List.of(p.getUserId()),
                new NotificationService.Draft(Notification.REMINDER, meus ? "Seus itens com discrepância" : "Discrepâncias da sprint",
                        composeTexto(r, tipos, meus), DiscrepanciaAvisoService.link(p.getSquadId()), null, p.getSquadId(),
                        "DISCREPANCIA_PESSOAL:" + p.getSquadId() + ":" + p.getUserId() + ":" + today),
                UserSignalService.NOTIFICATION);
        String canais = "Sino: " + enviados.size() + " pessoa(s)";
        if (!enviados.isEmpty()) {
            // "Meu Google Chat": o mesmo aviso vai tambem ao espaco da propria pessoa, se ela configurou um.
            var chat = userChatService.send(p.getUserId(), composeTexto(r, tipos, meus));
            if (chat.isPresent()) canais += chat.get().ok() ? "; Meu Chat: enviado" : "; Meu Chat: FALHOU";
        }
        fechar(p, today, !enviados.isEmpty(), canais, now);
    }

    private void fechar(DiscrepanciaAvisoPessoal p, LocalDate today, boolean enviou, String resultado, ZonedDateTime now) {
        p.setUltimoDiaProcessado(today);
        if (enviou) p.setUltimoEnvioEm(now.toLocalDateTime());
        p.setUltimoResultado(resultado.length() > 300 ? resultado.substring(0, 300) : resultado);
        repository.save(p);
    }

    // ---------------------------------------------------------------- texto e filtro

    /** Mantem so os itens cujo responsavel e a conta do Jira informada, e recalcula a contagem por tipo. */
    static SquadDiscrepanciasService.Resultado soDe(SquadDiscrepanciasService.Resultado r, String jiraAccountId) {
        List<SquadDiscrepanciasService.Item> itens = new ArrayList<>();
        for (SquadDiscrepanciasService.Item i : r.itens()) {
            if (i.responsavelId() != null && i.responsavelId().trim().equalsIgnoreCase(jiraAccountId.trim())) itens.add(i);
        }
        List<SquadDiscrepanciasService.Resumo> resumo = new ArrayList<>();
        for (SquadDiscrepanciasService.Resumo s : r.resumo()) {
            int n = (int) itens.stream().filter(i -> s.tipo().equals(i.tipo())).count();
            resumo.add(new SquadDiscrepanciasService.Resumo(s.tipo(), s.titulo(), n, s.descricao()));
        }
        return new SquadDiscrepanciasService.Resultado(r.sprintId(), r.sprintNome(), r.geradoEm(), resumo, itens);
    }

    static String composeTexto(SquadDiscrepanciasService.Resultado r, List<String> tipos, boolean meus) {
        int total = DiscrepanciaAvisoService.contar(r, tipos);
        String base = meus
                ? (total == 1 ? "1 item seu precisa de atenção" : total + " itens seus precisam de atenção")
                : total + " discrepância(s) na sprint";
        String detalhe = DiscrepanciaAvisoService.composeSinoText(r, tipos);
        detalhe = detalhe.substring(detalhe.indexOf("— ") + 2);
        StringBuilder sb = new StringBuilder(base).append(" — ").append(detalhe);
        if (meus) {
            List<String> chaves = new ArrayList<>();
            for (SquadDiscrepanciasService.Item i : r.itens()) {
                if (tipos.contains(i.tipo()) && !chaves.contains(i.chave())) chaves.add(i.chave());
            }
            if (!chaves.isEmpty()) {
                sb.append(" Ex.: ").append(String.join(", ", chaves.subList(0, Math.min(MAX_CHAVES, chaves.size()))));
                if (chaves.size() > MAX_CHAVES) sb.append(" e mais ").append(chaves.size() - MAX_CHAVES);
                sb.append(".");
            }
        }
        return sb.toString();
    }

    // ---------------------------------------------------------------- conversoes

    private Aviso toAviso(DiscrepanciaAvisoPessoal p, String squadId, String userId, String role, ZonedDateTime now) {
        String ultimo = p.getUltimoEnvioEm() == null ? null : p.getUltimoEnvioEm().atZone(DiscrepanciaAvisoService.ZONE).toInstant().toString();
        return new Aviso(p.isAtivo(), p.getEscopo(), p.getFrequencia(), DiscrepanciaAvisoService.parseDias(p.getDiasSemana()), p.getHora(),
                DiscrepanciaAvisoService.parseTipos(p.getTipos()), accessService.hasLeadershipLink(userId, squadId),
                jiraDe(userId, squadId) != null, ultimo, p.isAtivo() ? proximoEnvio(p, now) : null);
    }

    static String proximoEnvio(DiscrepanciaAvisoPessoal p, ZonedDateTime now) {
        LocalTime hora = DiscrepanciaAvisoService.parseHoraOuPadrao(p.getHora());
        for (int i = 0; i <= 8; i++) {
            LocalDate d = now.toLocalDate().plusDays(i);
            if (!isDiaAgendado(p, d)) continue;
            ZonedDateTime at = ZonedDateTime.of(d, hora, now.getZone());
            if (at.isAfter(now)) return at.toInstant().toString();
        }
        return null;
    }

    static DiscrepanciaAvisoPessoal padrao(String squadId, String userId) {
        return DiscrepanciaAvisoPessoal.builder().squadId(squadId).userId(userId).ativo(false).escopo(MEUS).frequencia("DIARIA")
                .diasSemana(DiscrepanciaAvisoService.joinInts(DiscrepanciaAvisoService.DIAS_UTEIS)).hora("08:00")
                .tipos(String.join(",", SquadDiscrepanciasService.TIPOS.stream().filter(t -> !SquadDiscrepanciasService.SEM_RESPONSAVEL.equals(t)).toList()))
                .build();
    }

    /** A conta do Jira da pessoa NESTA squad (linha do time reivindicada, ou users.jira_account_id que bate com o time). */
    private String jiraDe(String userId, String squadId) {
        return jiraIdentityService.contaNaSquad(userId, squadId);
    }

    private static ResponseStatusException bad(String msg) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, msg);
    }

    /** Precisa de vínculo NESTA squad (administrador sem vínculo não tem aviso pessoal dela). */
    private void requireMembro(String squadId, String userId, String role) {
        if (!accessService.hasMembershipLink(userId, squadId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, MSG_SEM_VINCULO);
        }
    }
}

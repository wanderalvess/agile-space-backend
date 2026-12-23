package com.agilespace.backend.service;

import com.agilespace.backend.domain.AcoesAvisoConfig;
import com.agilespace.backend.domain.Notification;
import com.agilespace.backend.domain.Squad;
import com.agilespace.backend.repository.AcoesAvisoConfigRepository;
import com.agilespace.backend.service.SquadCockpitService.Acao;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Aviso diário das ações da sprint (o "O que fazer agora" do Resumo da squad). A liderança liga por squad, escolhe a hora
 * e os canais. Uma vez por dia útil, depois da hora, lê as ações e só avisa se apareceu alguma que não estava na leitura
 * anterior. O envio roda no {@code AcoesAvisoScheduler}.
 *
 * <p>Privacidade: o Google Chat da squad é lido pelo time todo, então lá não vão as ações de carga de uma pessoa
 * ("Redistribuir trabalho de …") nem quem deve agir. O sino vai só para a liderança e leva tudo.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class AcoesAvisoService {

    public static final ZoneId ZONE = ZoneId.of("America/Sao_Paulo");
    static final String LINK = "/squad";
    static final String DEDUPE = "ACOES_AVISO:";
    static final String PADRAO_HORA = "09:00";
    static final int MAX_NO_AVISO = 5;

    private final AcoesAvisoConfigRepository repository;
    private final SquadAccessService accessService;
    private final SquadService squadService;
    private final SquadCockpitService cockpitService;
    private final SquadChatService chatService;
    private final NotificationService notificationService;
    private final SquadHoursService squadHoursService;

    @Value("${app.public-url:}")
    private String publicUrl;

    public record Aviso(boolean ativo, String hora, boolean canalChat, boolean canalSino, boolean chatConfigurado,
                        String ultimoEnvioEm, String proximoEnvioEm) {}

    public record AvisoRequest(Boolean ativo, String hora, Boolean canalChat, Boolean canalSino) {}

    public record TesteResposta(String resultado, String mensagem) {}

    static String link(String squadId) {
        if (squadId == null || squadId.isBlank()) return LINK;
        return LINK + "?squadId=" + java.net.URLEncoder.encode(squadId, java.nio.charset.StandardCharsets.UTF_8);
    }

    // ---------------------------------------------------------------- endpoints

    public Aviso get(String squadId, String userId, String role) {
        requireLeadership(squadId, userId);
        return toAviso(squadId, repository.findById(squadId).orElseGet(() -> padrao(squadId)), ZonedDateTime.now(ZONE));
    }

    public Aviso salvar(String squadId, String userId, String role, AvisoRequest req) {
        return salvar(squadId, userId, req, ZonedDateTime.now(ZONE));
    }

    Aviso salvar(String squadId, String userId, AvisoRequest req, ZonedDateTime now) {
        requireLeadership(squadId, userId);
        if (req == null) throw bad("Informe a configuração do aviso.");
        AcoesAvisoConfig cfg = repository.findById(squadId).orElseGet(() -> padrao(squadId));
        boolean ativo = req.ativo() != null ? req.ativo() : cfg.isAtivo();
        boolean chat = req.canalChat() != null ? req.canalChat() : cfg.isCanalChat();
        boolean sino = req.canalSino() != null ? req.canalSino() : cfg.isCanalSino();
        String hora = req.hora() == null ? cfg.getHora() : DiscrepanciaAvisoService.validarHora(req.hora());
        if (ativo && !chat && !sino) throw bad("Ligue ao menos um canal (Google Chat ou sino) para ativar o aviso.");
        if (ativo && chat && !chatService.status(squadId).configured()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, DiscrepanciaAvisoService.MSG_SEM_WEBHOOK);
        }
        boolean ligouAgora = ativo && !cfg.isAtivo();
        cfg.setAtivo(ativo);
        cfg.setHora(hora);
        cfg.setCanalChat(chat);
        cfg.setCanalSino(sino);
        cfg.setConfiguradoPor(userId);
        cfg.setConfiguradoEm(now.toLocalDateTime());
        // Ao ligar, o primeiro aviso conta como novas todas as ações de hoje: começa do zero.
        if (ligouAgora) cfg.setUltimasAcoes(null);
        // Ligou (ou mudou) depois do horário de hoje: começa no próximo dia útil, sem disparar de imediato.
        if (ativo && JiraHoursDigestService.isBusinessDay(now.toLocalDate()) && !now.toLocalTime().isBefore(LocalTime.parse(hora))) {
            cfg.setUltimoDiaProcessado(now.toLocalDate());
        }
        repository.save(cfg);
        return toAviso(squadId, cfg, now);
    }

    /** Manda ao Chat da squad como as ações estão agora, marcadas como teste. Não mexe no "o que já foi avisado". */
    public TesteResposta testar(String squadId, String userId, String role) {
        requireLeadership(squadId, userId);
        Squad squad = squadService.getSquad(squadId).orElseThrow(() ->
                new ResponseStatusException(HttpStatus.NOT_FOUND, "Squad sem configuração."));
        List<Acao> acoes = acoesDaSquad(squad, LocalDate.now(ZONE));
        String texto = "*TESTE — aviso das ações da sprint*\n"
                + "Mensagem de teste enviada pela liderança; o aviso de verdade sai uma vez por dia útil e só quando aparece ação nova.\n"
                + composeChat(squad, paraChat(acoes), paraChat(acoes).size(), publicUrl);
        return switch (chatService.postNow(squadId, texto)) {
            case SENT -> new TesteResposta("ENVIADO", "Mensagem de teste enviada ao Google Chat da squad.");
            case NOT_CONFIGURED -> new TesteResposta("SEM_CHAT", DiscrepanciaAvisoService.MSG_SEM_WEBHOOK);
            case FAILED -> new TesteResposta("FALHOU", "Não foi possível enviar ao Google Chat. Confira o espaço cadastrado e tente de novo.");
        };
    }

    // ---------------------------------------------------------------- agendador

    public int rodar(ZonedDateTime now) {
        int n = 0;
        for (AcoesAvisoConfig cfg : repository.findByAtivoTrue()) {
            if (!isDevido(cfg, now)) continue;
            try {
                processar(cfg, now);
                n++;
            } catch (Exception e) {
                log.error("[acoes-aviso] squad {}: falhou: {}", cfg.getSquadId(), e.getClass().getSimpleName());
            }
        }
        return n;
    }

    static boolean isDevido(AcoesAvisoConfig cfg, ZonedDateTime now) {
        if (!cfg.isAtivo()) return false;
        LocalDate today = now.toLocalDate();
        if (!JiraHoursDigestService.isBusinessDay(today)) return false;
        if (now.toLocalTime().isBefore(DiscrepanciaAvisoService.parseHoraOuPadrao(cfg.getHora()))) return false;
        return !today.equals(cfg.getUltimoDiaProcessado());
    }

    /** As ações com a visão da liderança (carga, horas, sem dono), na ordem de urgência. */
    List<Acao> acoesDaSquad(Squad squad, LocalDate today) {
        return SquadCockpitService.acoesDe(cockpitService.loadInputs(squad, squad.getId(), true, today));
    }

    /** Feriado cadastrado pela squad: hoje não sai aviso (sai no próximo dia agendado). */
    private boolean feriado(String squadId, LocalDate day) {
        return calendarService != null && calendarService.forSquad(squadId, day, day).isHoliday(day);
    }

    /** Opcional: montagem manual (testes) roda sem calendário. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private SquadCalendarService calendarService;

    void processar(AcoesAvisoConfig cfg, ZonedDateTime now) {
        LocalDate today = now.toLocalDate();
        String squadId = cfg.getSquadId();
        Squad squad = squadService.getSquad(squadId).orElse(null);
        if (squad == null) {
            fechar(cfg, today, false, "Squad não encontrada.", null, now);
            return;
        }
        if (feriado(squadId, today)) {
            fechar(cfg, today, false, "Feriado da squad: nada enviado.", cfg.getUltimasAcoes(), now);
            return;
        }
        List<Acao> acoes = acoesDaSquad(squad, today);
        Set<String> antes = parseIds(cfg.getUltimasAcoes());
        List<Acao> novas = novas(acoes, antes);
        String agora = joinIds(acoes);
        if (novas.isEmpty()) {
            fechar(cfg, today, false, acoes.isEmpty() ? "Sem ações: nada enviado." : "Nenhuma ação nova: nada enviado.", agora, now);
            return;
        }

        boolean enviou = false;
        StringBuilder res = new StringBuilder();
        if (cfg.isCanalChat()) {
            List<Acao> novasChat = paraChat(novas);
            if (novasChat.isEmpty()) {
                res.append("Chat: só ações de carga de pessoa (ficam no sino)");
            } else {
                SquadChatService.Delivery d = chatService.postNow(squadId, composeChat(squad, novasChat, paraChat(acoes).size(), publicUrl));
                res.append("Chat: ").append(d);
                enviou |= d == SquadChatService.Delivery.SENT;
            }
        }
        if (cfg.isCanalSino()) {
            try {
                Set<String> leaders = new LinkedHashSet<>(squadHoursService.leadershipUserIds(squad));
                Set<String> notified = leaders.isEmpty() ? Set.of() : notificationService.notifyUsers(leaders,
                        new NotificationService.Draft(Notification.REMINDER, "Ações da sprint", composeSino(novas, acoes.size()),
                                link(squadId), null, squadId, DEDUPE + squadId + ":" + today),
                        UserSignalService.NOTIFICATION);
                if (res.length() > 0) res.append("; ");
                res.append("Sino: ").append(notified.size()).append(" pessoa(s)");
                enviou |= !notified.isEmpty();
            } catch (RuntimeException e) {
                log.error("[acoes-aviso] squad {}: sino falhou: {}", squadId, e.getClass().getSimpleName());
                if (res.length() > 0) res.append("; ");
                res.append("Sino: FALHOU");
            }
        }
        fechar(cfg, today, enviou, res.toString(), agora, now);
        log.info("[acoes-aviso] squad {} {}: {} nova(s); {}", squadId, today, novas.size(), res);
    }

    private void fechar(AcoesAvisoConfig cfg, LocalDate today, boolean enviou, String resultado, String ids, ZonedDateTime now) {
        cfg.setUltimoDiaProcessado(today);
        if (enviou) cfg.setUltimoEnvioEm(now.toLocalDateTime());
        if (ids != null) cfg.setUltimasAcoes(ids);
        cfg.setUltimoResultado(resultado.length() > 300 ? resultado.substring(0, 300) : resultado);
        repository.save(cfg);
    }

    // ---------------------------------------------------------------- conta pura

    /** As ações cujo id não estava na leitura anterior. Ação sem id (não deveria haver) conta como nova. */
    static List<Acao> novas(List<Acao> acoes, Set<String> antes) {
        List<Acao> out = new ArrayList<>();
        for (Acao a : acoes) if (a.id() == null || !antes.contains(a.id())) out.add(a);
        return out;
    }

    /** O Chat é do time todo: fora as ações de carga de uma pessoa. */
    static List<Acao> paraChat(List<Acao> acoes) {
        return acoes.stream().filter(a -> a.id() == null || !a.id().startsWith("carga:")).toList();
    }

    static String composeChat(Squad squad, List<Acao> mostrar, int total, String publicUrl) {
        String nome = squad.getJiraProjectKey() != null && !squad.getJiraProjectKey().isBlank() ? squad.getJiraProjectKey() : squad.getName();
        StringBuilder sb = new StringBuilder("*Ações da sprint — ").append(nome).append("*");
        if (mostrar.isEmpty()) {
            sb.append("\nNenhuma ação para hoje.");
        } else {
            sb.append("\n").append(mostrar.size() == 1 ? "1 ação nova:" : mostrar.size() + " ações novas:");
            int n = 0;
            for (Acao a : mostrar) {
                if (n == MAX_NO_AVISO) break;
                sb.append("\n• *").append(a.texto()).append("*");
                if (a.porque() != null && !a.porque().isBlank()) sb.append(" — ").append(a.porque());
                n++;
            }
            if (mostrar.size() > n) sb.append("\n… e mais ").append(mostrar.size() - n);
            if (total > mostrar.size()) sb.append("\n").append(total).append(total == 1 ? " ação aberta no total." : " ações abertas no total.");
        }
        if (publicUrl != null && !publicUrl.isBlank()) {
            String base = publicUrl.trim();
            while (base.endsWith("/")) base = base.substring(0, base.length() - 1);
            sb.append("\n\nAbrir no portal: ").append(base).append(link(squad.getId()));
        }
        return sb.toString();
    }

    static String composeSino(List<Acao> novas, int total) {
        StringBuilder sb = new StringBuilder(novas.size() == 1 ? "1 ação nova" : novas.size() + " ações novas");
        if (total > novas.size()) sb.append(" (").append(total).append(" no total)");
        sb.append(": ");
        List<String> textos = novas.stream().limit(3).map(Acao::texto).toList();
        sb.append(String.join("; ", textos));
        if (novas.size() > 3) sb.append(" e mais ").append(novas.size() - 3);
        return sb.append('.').toString();
    }

    static Set<String> parseIds(String s) {
        Set<String> out = new LinkedHashSet<>();
        if (s == null) return out;
        for (String l : s.split("\n")) if (!l.isBlank()) out.add(l.trim());
        return out;
    }

    static String joinIds(List<Acao> acoes) {
        return String.join("\n", acoes.stream().map(Acao::id).filter(java.util.Objects::nonNull).toList());
    }

    // ---------------------------------------------------------------- conversões

    private Aviso toAviso(String squadId, AcoesAvisoConfig c, ZonedDateTime now) {
        boolean chat = chatService.status(squadId).configured();
        String ultimo = c.getUltimoEnvioEm() == null ? null : c.getUltimoEnvioEm().atZone(ZONE).toInstant().toString();
        return new Aviso(c.isAtivo(), c.getHora(), c.isCanalChat(), c.isCanalSino(), chat, ultimo, c.isAtivo() ? proximaLeitura(c, now) : null);
    }

    /** Próxima leitura agendada (ISO em UTC). O envio só acontece se houver ação nova. */
    static String proximaLeitura(AcoesAvisoConfig c, ZonedDateTime now) {
        LocalTime hora = DiscrepanciaAvisoService.parseHoraOuPadrao(c.getHora());
        for (int i = 0; i <= 8; i++) {
            LocalDate d = now.toLocalDate().plusDays(i);
            if (!JiraHoursDigestService.isBusinessDay(d)) continue;
            if (d.equals(c.getUltimoDiaProcessado())) continue;
            ZonedDateTime at = ZonedDateTime.of(d, hora, now.getZone());
            if (at.isAfter(now) || i == 0) return (at.isAfter(now) ? at : now).toInstant().toString();
        }
        return null;
    }

    static AcoesAvisoConfig padrao(String squadId) {
        return AcoesAvisoConfig.builder().squadId(squadId).ativo(false).hora(PADRAO_HORA).canalChat(true).canalSino(true).build();
    }

    private static ResponseStatusException bad(String msg) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, msg);
    }

    /** Mesma regra dos outros avisos da squad: só quem tem vínculo de liderança nesta squad. */
    private void requireLeadership(String squadId, String userId) {
        if (!accessService.hasLeadershipLink(userId, squadId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Só a liderança desta squad configura os avisos da squad.");
        }
    }
}

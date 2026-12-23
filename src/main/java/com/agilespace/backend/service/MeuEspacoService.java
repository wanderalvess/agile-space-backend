package com.agilespace.backend.service;

import com.agilespace.backend.domain.ActionPlan;
import com.agilespace.backend.domain.ActionPlanTask;
import com.agilespace.backend.domain.HealthCheckBoard;
import com.agilespace.backend.domain.RetroBoard;
import com.agilespace.backend.domain.RetroCard;
import com.agilespace.backend.domain.Squad;
import com.agilespace.backend.domain.SquadIssueSnapshot;
import com.agilespace.backend.domain.SquadMember;
import com.agilespace.backend.domain.SquadMetricsRollup;
import com.agilespace.backend.domain.UserJiraConfig;
import com.agilespace.backend.repository.ActionPlanTaskRepository;
import com.agilespace.backend.repository.HealthCheckBoardRepository;
import com.agilespace.backend.repository.HealthCheckVoteRepository;
import com.agilespace.backend.repository.RetroCardRepository;
import com.agilespace.backend.repository.UserJiraConfigRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * "Meu espaço": o que o Portal já sabe sobre a própria pessoa, junto num lugar. O que precisa dela hoje (ações com prazo,
 * radar sem resposta, itens parados), os dias em que não se esperam horas e as sessões de que participou. Só lê, só
 * devolve o que é de quem pergunta e só olha as squads que ela alcança hoje.
 */
@Service
@RequiredArgsConstructor
public class MeuEspacoService {

    static final ZoneId ZONE = ZoneId.of("America/Sao_Paulo");
    static final int LIMITE_PARADO = 3;
    /** Ação com prazo mais longe que isso ainda não pede nada hoje. */
    static final int DIAS_DO_PRAZO = 7;
    static final int DIAS_DOS_PLANOS = 180;
    static final int DIAS_DO_RADAR = 30;
    static final int MAX_PENDENCIAS = 20;
    static final int MAX_DIAS = 366;
    static final double HORAS_PADRAO = 8;

    static final String ACAO = "ACAO", RADAR = "RADAR", PARADO = "PARADO";

    private final SquadAudienceService audienceService;
    private final RitualSessionService ritualSessionService;
    private final ActionPlanTaskRepository taskRepository;
    private final RetroCardRepository retroCardRepository;
    private final HealthCheckBoardRepository healthRepository;
    private final HealthCheckVoteRepository voteRepository;
    private final JiraIdentityService identityService;
    private final SquadService squadService;
    private final SquadCalendarService calendarService;
    private final UserJiraConfigRepository jiraConfigRepository;

    /**
     * {@code dias}: para ACAO, dias até o prazo (negativo = atrasada; nulo = sem prazo); para PARADO, há quantos dias.
     * {@code link}: caminho do Portal ou endereço http(s) da issue; nulo quando não há para onde ir.
     */
    public record Pendencia(String tipo, String titulo, String detalhe, Integer dias, String squadId, String link, String origemId) { }

    public record Hoje(List<Pendencia> pendencias, int total) { }

    /** {@code folgas}: dia (aaaa-mm-dd) → motivo, dos dias úteis em que não se esperam horas da pessoa. */
    public record Calendario(Map<String, String> folgas, double horasPorDia, Sprint sprint) { }

    /** A sprint ativa da squad da sessão; nula quando não se sabem as datas. */
    public record Sprint(String nome, LocalDate de, LocalDate ate) { }

    // ---------------------------------------------------------------- o que precisa de mim

    @Transactional(readOnly = true)
    public Hoje hoje(String userId, String role) {
        return hoje(userId, role, LocalDate.now(ZONE), Instant.now());
    }

    Hoje hoje(String userId, String role, LocalDate today, Instant now) {
        SquadAudienceService.UserContext ctx = contexto(userId, role);
        List<Pendencia> out = new ArrayList<>();
        Set<String> squads = maiusculas(ctx.squadIds());
        if (!squads.isEmpty()) {
            out.addAll(acoes(ctx, squads, today).stream().filter(a -> a.dias() == null || a.dias() <= DIAS_DO_PRAZO).toList());
            out.addAll(radares(userId, squads, now));
        }
        out.addAll(parados(userId));
        out.sort(Comparator.comparingInt(MeuEspacoService::urgencia).thenComparing(p -> p.dias() == null ? 0 : PARADO.equals(p.tipo()) ? -p.dias() : p.dias()));
        return new Hoje(out.stream().limit(MAX_PENDENCIAS).toList(), out.size());
    }

    /** Atrasada, vence até amanhã, radar aberto, item parado, resto da semana, sem prazo. */
    static int urgencia(Pendencia p) {
        if (RADAR.equals(p.tipo())) return 2;
        if (PARADO.equals(p.tipo())) return 3;
        if (p.dias() == null) return 5;
        return p.dias() < 0 ? 0 : p.dias() <= 1 ? 1 : 4;
    }

    /** As ações abertas em que a pessoa é a responsável: dos planos de ação e das retros que ainda não viraram plano. */
    private List<Pendencia> acoes(SquadAudienceService.UserContext ctx, Set<String> squads, LocalDate today) {
        LocalDateTime desde = today.minusDays(DIAS_DOS_PLANOS).atStartOfDay();
        String userId = ctx.user().getId();
        String nome = ctx.user().getName();
        List<Pendencia> out = new ArrayList<>();
        Set<String> retrosComPlano = new HashSet<>();
        for (Object[] row : taskRepository.findAbertasComResponsavel(squads, desde)) {
            ActionPlanTask t = (ActionPlanTask) row[0];
            ActionPlan p = (ActionPlan) row[1];
            if ("RETRO".equals(p.getSourceType()) && p.getSourceId() != null) retrosComPlano.add(p.getSourceId());
            boolean visivel = Boolean.TRUE.equals(p.getIsPublic()) || userId.equals(p.getCreatorId())
                    || (p.getParticipantIds() != null && p.getParticipantIds().contains(userId));
            if (!visivel || !ehResponsavel(t.getWho(), nome)) continue;
            out.add(new Pendencia(ACAO, t.getWhat(), p.getTitle(), ate(t.getDueDate(), today), p.getSquadId(), "/action-plan/" + p.getId(),
                    p.getSourceId()));
        }
        Set<String> vistas = new HashSet<>();
        for (Object[] row : retroCardRepository.findAcoesAbertas(squads, desde)) {
            RetroCard c = (RetroCard) row[0];
            RetroBoard b = (RetroBoard) row[1];
            if (!ehResponsavel(c.getAssignee(), nome)) continue;
            // A mesma ação trazida de retro em retro conta uma vez, a mais nova; se a retro já virou plano, vale o plano.
            if (!vistas.add(PersonIdentity.nameKey(c.getContent())) || retrosComPlano.contains(b.getId())) continue;
            out.add(new Pendencia(ACAO, c.getContent(), b.getTitle(), ate(data(c.getDueDate()), today), b.getSquadId(), "/retro/" + b.getId(), b.getId()));
        }
        return out;
    }

    /**
     * O responsável é texto livre ("Ana Souza", "Ana Souza e Beto"): casa pelo nome inteiro, sem acento nem caixa. Primeiro
     * nome sozinho não basta (há homônimos).
     */
    static boolean ehResponsavel(String quem, String nome) {
        String eu = PersonIdentity.nameKey(nome);
        if (quem == null || eu.isEmpty()) return false;
        for (String parte : quem.split("[,;/&]|\\s+e\\s+")) if (PersonIdentity.nameKey(parte).equals(eu)) return true;
        return false;
    }

    private List<Pendencia> radares(String userId, Set<String> squads, Instant now) {
        List<Pendencia> out = new ArrayList<>();
        String desde = now.minus(DIAS_DO_RADAR, ChronoUnit.DAYS).truncatedTo(ChronoUnit.SECONDS).toString();
        for (HealthCheckBoard b : healthRepository.findCollectingByTeams(squads, desde, PageRequest.of(0, 20))) {
            if (!voteRepository.findByBoardIdAndParticipantId(b.getId(), userId).isEmpty()) continue;
            String nome = b.getSprintName() == null || b.getSprintName().isBlank() ? "Radar de clima" : b.getSprintName();
            out.add(new Pendencia(RADAR, "Radar de clima esperando a sua resposta", nome, null, b.getTeam(), "/health-check/" + b.getId(), b.getId()));
        }
        return out;
    }

    /** Itens da sprint ativa atribuídos à pessoa e sem movimento há {@link #LIMITE_PARADO} dias ou mais. */
    private List<Pendencia> parados(String userId) {
        List<Pendencia> out = new ArrayList<>();
        Set<String> vistos = new HashSet<>();
        String jira = MeuTrabalhoService.urlBase(jiraConfigRepository.findById(userId).map(UserJiraConfig::getDomain).orElse(""));
        for (SquadMember m : identityService.linhasDaPessoa(userId)) {
            Squad squad = squadService.getSquad(m.getSquadId()).orElse(null);
            if (squad == null || squad.getActiveSprintId() == null) continue;
            for (SquadIssueSnapshot i : squadService.getIssues(m.getSquadId(), squad.getActiveSprintId())) {
                if (i.getAssigneeId() == null || !i.getAssigneeId().trim().equalsIgnoreCase(m.getJiraAccountId().trim())) continue;
                if ("done".equals(i.getStatusCategory()) || i.getStaleSinceDays() == null || i.getStaleSinceDays() < LIMITE_PARADO) continue;
                if (!vistos.add(i.getJiraKey())) continue;
                out.add(new Pendencia(PARADO, i.getJiraKey() + (i.getTitle() == null ? "" : " · " + i.getTitle()), i.getStatus(),
                        i.getStaleSinceDays(), m.getSquadId(), jira.isEmpty() ? null : jira + "/browse/" + i.getJiraKey(), i.getJiraKey()));
            }
        }
        return out;
    }

    // ---------------------------------------------------------------- calendário

    /** Feriados das squads da pessoa e as ausências dela no período. Feriado em qualquer squad vale (mesma regra dos avisos). */
    @Transactional(readOnly = true)
    public Calendario calendario(String userId, String role, LocalDate de, LocalDate ate) {
        if (de == null || ate == null || ate.isBefore(de) || de.plusDays(MAX_DIAS).isBefore(ate)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Período inválido.");
        }
        Map<String, String> folgas = new TreeMap<>();
        double horas = 0;
        for (SquadMember m : identityService.linhasDaPessoa(userId)) {
            if (m.getCapacityHoursPerDay() != null) horas = Math.max(horas, m.getCapacityHoursPerDay());
            SquadCalendarService.Calendar cal = calendarService.forSquad(m.getSquadId(), de, ate);
            String conta = m.getJiraAccountId().toLowerCase(Locale.ROOT);
            for (LocalDate d = de; !d.isAfter(ate); d = d.plusDays(1)) {
                if (!SquadHoursService.isBusinessDay(d)) continue;
                if (cal.isHoliday(d)) folgas.putIfAbsent(d.toString(), ou(cal.holidayLabel(d), "Feriado"));
                else if (cal.isAbsent(conta, d)) folgas.putIfAbsent(d.toString(), ou(cal.absenceOf(conta, d), "Ausência"));
            }
        }
        return new Calendario(folgas, horas > 0 ? horas : HORAS_PADRAO, sprint(userId, role));
    }

    private Sprint sprint(String userId, String role) {
        String squadId = audienceService.contextFor(userId, role).map(SquadAudienceService.UserContext::currentSquadId).orElse(null);
        if (squadId == null) return null;
        SquadMetricsRollup r = squadService.getRollup(squadId).orElse(null);
        if (r == null || r.getExtraMetrics() == null) return null;
        LocalDate de = SquadCalendarService.isoDay(r.getExtraMetrics().path("activeSprintStart").asText(null));
        LocalDate ate = SquadCalendarService.isoDay(r.getExtraMetrics().path("activeSprintEnd").asText(null));
        return de == null || ate == null || ate.isBefore(de) ? null : new Sprint(r.getSprintName(), de, ate);
    }

    // ---------------------------------------------------------------- histórico

    /** Uma sessão da pessoa com quantas ações abertas dela nasceram ali. */
    public record Sessao(RitualSessionService.Minha sessao, int minhasAcoes) { }

    @Transactional(readOnly = true)
    public List<Sessao> historico(String userId, String role) {
        SquadAudienceService.UserContext ctx = contexto(userId, role);
        Set<String> squads = maiusculas(ctx.squadIds());
        List<Pendencia> acoes = squads.isEmpty() ? List.of() : acoes(ctx, squads, LocalDate.now(ZONE));
        return ritualSessionService.minhas(userId, ctx.squadIds(), Instant.now()).stream()
                .map(s -> new Sessao(s, (int) acoes.stream().filter(a -> s.id().equals(a.origemId())).count())).toList();
    }

    // ---------------------------------------------------------------- apoio

    private SquadAudienceService.UserContext contexto(String userId, String role) {
        return audienceService.contextFor(userId, role)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Sessão inválida."));
    }

    private static Set<String> maiusculas(Collection<String> ids) {
        Set<String> out = new LinkedHashSet<>();
        for (String s : ids) if (s != null && !s.isBlank()) out.add(s.trim().toUpperCase(Locale.ROOT));
        return out;
    }

    private static Integer ate(LocalDate prazo, LocalDate today) {
        return prazo == null ? null : (int) ChronoUnit.DAYS.between(today, prazo);
    }

    static LocalDate data(String iso) {
        if (iso == null || iso.length() < 10) return null;
        try {
            return LocalDate.parse(iso.substring(0, 10));
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static String ou(String v, String padrao) {
        return v == null || v.isBlank() ? padrao : v;
    }
}

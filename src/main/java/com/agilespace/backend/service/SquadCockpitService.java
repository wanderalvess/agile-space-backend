package com.agilespace.backend.service;

import com.agilespace.backend.domain.Squad;
import com.agilespace.backend.domain.SquadDailySnapshot;
import com.agilespace.backend.domain.SquadIssueSnapshot;
import com.agilespace.backend.domain.SquadMember;
import com.agilespace.backend.domain.SquadWorklogDay;
import com.agilespace.backend.repository.SquadDailySnapshotRepository;
import com.agilespace.backend.repository.SquadIssueSnapshotRepository;
import com.agilespace.backend.repository.SquadMemberRepository;
import com.agilespace.backend.repository.SquadWorklogDayRepository;
import com.agilespace.backend.service.SquadCalendarService.Calendar;
import com.agilespace.backend.service.SquadCockpitStore.CloseItem;
import com.agilespace.backend.service.SquadCockpitStore.Transition;
import com.fasterxml.jackson.databind.JsonNode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Cockpit da sprint: um veredito (saúde), o que fazer agora e os critérios que o sustentam, tudo em horas e por regra
 * (nenhuma conta usa IA). Sem dado suficiente o critério volta {@code sem-dado} com o motivo, nunca um zero ou um verde
 * inventado. A conta é pura ({@link #compute}) e testável; o resto só carrega os dados.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class SquadCockpitService {

    public static final String OK = "ok";
    public static final String ATENCAO = "atencao";
    public static final String CRITICO = "critico";
    public static final String SEM_DADO = "sem-dado";

    private static final ZoneId ZONE = ZoneId.of("America/Sao_Paulo");
    private static final DateTimeFormatter JIRA_DATETIME = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSZ");
    private static final double DEFAULT_CAPACITY = 6.0;
    private static final int CYCLE_DAYS = 90;
    private static final int MIN_CYCLE_SAMPLES = 5;

    // Limites propostos (ver o cockpit no canvas); a calibração por squad vem depois de 3 a 5 sprints reais.
    static final double SPILL_Y = 15, SPILL_R = 35;          // % do escopo previsto para sobrar
    static final double EARLY_PHASE = 0.30;                  // até aqui a previsão não passa de atenção
    static final double SCOPE_Y = 10, SCOPE_R = 20;          // % (entrou + saiu) / comprometido
    static final double HOURS_Y = 85, HOURS_R = 70;          // % lançado / esperado (abaixo de)
    static final int AGING_Y = 1, AGING_R = 3;               // itens acima do limite da squad
    static final int BLOCKER_AGE_Y = 2, BLOCKER_AGE_R = 4;   // dias úteis do impedimento mais antigo
    static final int BLOCKER_COUNT_Y = 3, BLOCKER_COUNT_R = 4;
    static final double LOAD_HIGH = 100, LOAD_OVER = 120, LOAD_FREE = 60;

    private final SquadService squadService;
    private final SquadCalendarService calendarService;
    private final SquadAccessService accessService;
    private final SquadIssueSnapshotRepository issueRepository;
    private final SquadDailySnapshotRepository dailyRepository;
    private final SquadMemberRepository memberRepository;
    private final SquadWorklogDayRepository worklogRepository;
    private final SquadCockpitStore store;

    /** Até que dia as horas do Jira já foram lidas. Opcional para os testes que montam a classe à mão. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.agilespace.backend.repository.SquadWorklogSyncRepository worklogSyncRepository;

    // ---------------------------------------------------------------- resposta

    public record Criterio(String id, String titulo, String estado, Double valor, String unidade, String detalhe,
                           Double variacaoOntem, String limites) {}

    /**
     * Uma ação de "O que fazer agora". {@code id} é estável enquanto a causa existir (ex.: "impedimento:VD-1"): o aviso
     * diário compara com o que já mandou para só avisar do que é novo. {@code link}: para onde ir resolver, quando há.
     */
    public record Acao(String id, String texto, String porque, String quem, String link) {
        public Acao(String texto, String porque, String quem) {
            this(null, texto, porque, quem, null);
        }
    }

    /** {@code acoesOcultas}: quantas ações ficaram fora das {@link #MAX_ACOES} mostradas. */
    public record Saude(String estado, String titulo, List<String> diagnostico, List<Acao> acoes, int acoesOcultas) {
        public Saude(String estado, String titulo, List<String> diagnostico, List<Acao> acoes) {
            this(estado, titulo, diagnostico, acoes, 0);
        }
    }

    static final int MAX_ACOES = 5;
    static final String LINK_DISCREPANCIAS = "/squad/metricas?pergunta=discrepancias";

    public record Impedimento(String chave, String titulo, String responsavel, String motivo, Integer diasUteis, Double horas) {}

    /**
     * Uma pessoa na sprint (só liderança). {@code contaId} é a chave do roster (para listar os itens dela); os itens e as
     * horas estimadas e restantes são os da sprint ativa atribuídos a ela.
     */
    public record Pessoa(String nome, String papel, Double horasLancadas, Double horasEsperadas, Double cargaPercentual,
                         int emAndamento, String sinal, String contaId, int itensConcluidos, int itensAFazer,
                         Double horasEstimadas, Double horasRestantes) {
        public Pessoa(String nome, String papel, Double horasLancadas, Double horasEsperadas, Double cargaPercentual, int emAndamento, String sinal) {
            this(nome, papel, horasLancadas, horasEsperadas, cargaPercentual, emAndamento, sinal, null, 0, 0, null, null);
        }
    }

    /** Um papel inteiro (Developer, QA...) na sprint: horas, itens e carga somados das pessoas do papel. Só liderança. */
    public record PapelResumo(String papel, int pessoas, Double horasLancadas, Double horasEsperadas, Double aderenciaPct,
                              int itensConcluidos, int itensEmAndamento, int itensAFazer, Double horasEstimadas,
                              Double horasRestantes, Double cargaPercentual) {}

    public record PontoBurnup(String dia, Double escopoH, Double entregueH) {}

    public record Burnup(List<PontoBurnup> pontos, List<String> diasUteis, Double escopoInicialH, Double projecaoFinalH, String leitura) {}

    public record MudancaEscopo(String dia, String chave, String titulo, String movimento, Double horas) {}

    public record ItemAberto(String chave, String titulo, String responsavel, String statusNoFechamento, String hoje) {}

    public record Fechamento(String sprintId, String fechouEm, List<ItemAberto> itens) {}

    public record Planejamento(String estado, Double entregaMediaH, Double comprometidoSobreMediaPercentual,
                               Double previsibilidadePercentual, int sprintsConsideradas, String detalhe) {}

    public record Cockpit(String squadId, String sprintId, String sprintNome, String inicio, String fim, int diaUtilAtual,
                          int diasUteisTotal, boolean lideranca, Saude saude, List<Criterio> criterios,
                          List<Impedimento> impedimentos, List<Pessoa> pessoas, List<PapelResumo> papeis, Burnup burnup,
                          List<MudancaEscopo> mudancas, Fechamento fechamentoAnterior, Planejamento planejamento,
                          String geradoEm) {}

    // ----------------------------------------------------------------- entradas da conta pura

    record Inputs(String squadId, String sprintId, String sprintNome, LocalDate today, LocalDate sprintStart, LocalDate sprintEnd,
                  Calendar calendar, List<SquadIssueSnapshot> issues, List<Transition> transitions, boolean hasHistory,
                  List<SquadDailySnapshot> daily, List<SquadMember> roster, double defaultCapacity,
                  List<SquadWorklogDay> worklogs, List<CloseItem> closeItems, Map<String, SquadIssueSnapshot> byKey,
                  List<SquadIssueSnapshot> allIssues, boolean leadership, HorasLidas horasLidas) {

        /** Sem dizer a cobertura das horas: vale como lidas da sprint inteira até hoje. */
        Inputs(String squadId, String sprintId, String sprintNome, LocalDate today, LocalDate sprintStart, LocalDate sprintEnd,
               Calendar calendar, List<SquadIssueSnapshot> issues, List<Transition> transitions, boolean hasHistory,
               List<SquadDailySnapshot> daily, List<SquadMember> roster, double defaultCapacity,
               List<SquadWorklogDay> worklogs, List<CloseItem> closeItems, Map<String, SquadIssueSnapshot> byKey,
               List<SquadIssueSnapshot> allIssues, boolean leadership) {
            this(squadId, sprintId, sprintNome, today, sprintStart, sprintEnd, calendar, issues, transitions, hasHistory, daily, roster,
                    defaultCapacity, worklogs, closeItems, byKey, allIssues, leadership,
                    sprintStart == null ? null : new HorasLidas(sprintStart, today));
        }
    }

    /**
     * Dias da sprint cujas horas já foram lidas do Jira. A leitura vai só até o dia útil anterior: cobrar o dia de hoje,
     * ou uma squad nunca lida, faria a tela dizer que ninguém lançou.
     */
    record HorasLidas(LocalDate de, LocalDate ate) {

        boolean cobre(LocalDate d) {
            return d != null && !d.isBefore(de) && !d.isAfter(ate);
        }

        /** A interseção da janela lida com a sprint; nula se nada da sprint foi lido ainda. */
        static HorasLidas de(com.agilespace.backend.domain.SquadWorklogSync sync, LocalDate sprintStart, LocalDate sprintEnd, LocalDate today) {
            if (sync == null || sync.getSyncedAt() == null || sync.getWindowFrom() == null || sync.getWindowTo() == null
                    || sprintStart == null) return null;
            LocalDate de = sync.getWindowFrom().isAfter(sprintStart) ? sync.getWindowFrom() : sprintStart;
            LocalDate ate = sync.getWindowTo().isBefore(today) ? sync.getWindowTo() : today.minusDays(1);
            if (sprintEnd != null && ate.isAfter(sprintEnd)) ate = sprintEnd;
            return ate.isBefore(de) ? null : new HorasLidas(de, ate);
        }
    }

    // ----------------------------------------------------------------- carregar

    public Cockpit load(String squadId, String userId, String role, LocalDate today) {
        Squad squad = squadService.getSquad(squadId)
                .orElseThrow(() -> new org.springframework.web.server.ResponseStatusException(
                        org.springframework.http.HttpStatus.NOT_FOUND, "Squad sem configuração."));
        boolean leadership = accessService.isSquadLeadership(squadId, userId, role);
        return compute(loadInputs(squad, squadId, leadership, today));
    }

    /**
     * Cache curto do que {@link #loadInputs} lê. Resumo, Métricas, discrepâncias e cartões da mesma squad pedem os
     * mesmos dados quase ao mesmo tempo (e de novo a cada troca de aba); cada leitura passa por todas as issues da
     * squad, transições, 180 dias de snapshots e worklogs. A chave leva a última sincronização e o fim da última
     * alteração da squad: sincronizar ou mudar a configuração já faz ler de novo, sem precisar avisar ninguém.
     * O resto (time, feriados) pode ficar até {@code INPUTS_TTL} atrasado.
     */
    static final java.time.Duration INPUTS_TTL = java.time.Duration.ofSeconds(45);
    private static final int INPUTS_MAX = 200;
    private record CachedInputs(Instant at, Inputs inputs) {}
    private final Map<String, CachedInputs> inputsCache = new java.util.concurrent.ConcurrentHashMap<>();

    /** Horas lidas do Jira, capacidade ou papel mudaram: a próxima leitura da squad vai ao banco. */
    @org.springframework.context.event.EventListener
    public void onSquadDadosMudaram(SquadDadosMudaram e) {
        if (e == null || e.squadId() == null) return;
        String prefix = e.squadId() + "|";
        inputsCache.keySet().removeIf(k -> k.startsWith(prefix));
    }

    static String inputsKey(Squad squad, String squadId, boolean leadership, LocalDate today) {
        return squadId + "|" + leadership + "|" + today + "|" + squad.getActiveSprintId() + "|" + squad.getLastSyncAt() + "|" + squad.getUpdatedAt();
    }

    /** Dados da sprint ativa carregados do banco; compartilhado com as discrepâncias (mesma regra de "parados"). */
    Inputs loadInputs(Squad squad, String squadId, boolean leadership, LocalDate today) {
        String key = inputsKey(squad, squadId, leadership, today);
        Instant now = Instant.now();
        CachedInputs hit = inputsCache.get(key);
        if (hit != null && hit.at().plus(INPUTS_TTL).isAfter(now)) return hit.inputs();
        Inputs fresh = readInputs(squad, squadId, leadership, today);
        if (inputsCache.size() >= INPUTS_MAX) inputsCache.entrySet().removeIf(e -> !e.getValue().at().plus(INPUTS_TTL).isAfter(now));
        if (inputsCache.size() < INPUTS_MAX) inputsCache.put(key, new CachedInputs(now, fresh));
        return fresh;
    }

    private Inputs readInputs(Squad squad, String squadId, boolean leadership, LocalDate today) {
        String sprintId = squad.getActiveSprintId();

        LocalDate start = null, end = null;
        String sprintNome = null;
        var plan = calendarService.sprintDates(squad);
        if (plan.isPresent()) {
            start = plan.get().start();
            end = plan.get().end();
        }
        JsonNode hist = squad.getSprintHistory();
        if (hist != null && hist.isArray() && sprintId != null) {
            for (JsonNode h : hist) {
                if (!sprintId.equals(h.path("sprintId").asText(""))) continue;
                sprintNome = h.path("sprintName").asText(null);
                if (start == null) start = SquadCalendarService.isoDay(h.path("sprintStart").asText(null));
                if (end == null) end = SquadCalendarService.isoDay(h.path("sprintEnd").asText(null));
            }
        }

        List<SquadIssueSnapshot> issues = sprintId == null ? List.of() : nullSafe(squadService.getIssues(squadId, sprintId));
        List<SquadIssueSnapshot> all = nullSafe(issueRepository.findBySquadId(squadId));
        Map<String, SquadIssueSnapshot> byKey = new HashMap<>();
        for (SquadIssueSnapshot s : all) byKey.putIfAbsent(s.getJiraKey(), s);
        for (SquadIssueSnapshot s : issues) byKey.put(s.getJiraKey(), s);

        LocalDate from = start != null ? start : today.minusDays(14);
        LocalDate to = end != null ? end : today;
        // O tempo de ciclo e a idade dos itens olham 90 dias para trás: os feriados desse período também precisam vir.
        LocalDate calFrom = from.isBefore(today.minusDays(CYCLE_DAYS)) ? from : today.minusDays(CYCLE_DAYS);
        Calendar cal = calendarService.forSquad(squadId, calFrom, to.isBefore(today) ? today : to);
        Instant since = today.minusDays(CYCLE_DAYS).atStartOfDay(ZONE).toInstant();
        List<Transition> transitions = store.transitionsSince(squadId, since);
        boolean hasHistory = store.countTransitions(squadId) > 0;
        List<SquadDailySnapshot> daily = nullSafe(dailyRepository
                .findBySquadIdAndSnapshotDateGreaterThanEqualOrderBySnapshotDateAsc(squadId, today.minusDays(180).toString()));
        List<SquadMember> roster = leadership ? hoursRoster(squadId) : List.of();
        List<SquadWorklogDay> worklogs = leadership ? nullSafe(worklogRepository.findBySquadIdAndWorkDayBetween(squadId, from, to)) : List.of();
        HorasLidas lidas = !leadership || worklogSyncRepository == null ? null
                : HorasLidas.de(worklogSyncRepository.findById(squadId).orElse(null), start, end, today);
        double defCap = squad.getDefaultDailyCapacityHours() != null ? squad.getDefaultDailyCapacityHours() : DEFAULT_CAPACITY;

        // Listas imutáveis: o mesmo Inputs pode servir várias leituras (cache acima), ninguém pode mexer nele.
        Inputs in = new Inputs(squadId, sprintId, sprintNome, today, start, end, cal, List.copyOf(issues), List.copyOf(transitions), hasHistory,
                List.copyOf(HorasUnicas.historico(daily, all)), List.copyOf(roster), defCap, List.copyOf(worklogs), List.copyOf(nullSafe(store.latestCloseItems(squadId))),
                java.util.Collections.unmodifiableMap(byKey), List.copyOf(all), leadership, lidas);
        return in;
    }

    /**
     * Capacidade 0 h/dia = fora desta sprint (a pessoa foi para outra squad por um tempo): não entra nas horas esperadas,
     * na carga, no "sem apontamento" nem no aviso de horas. Quem volta ganha a capacidade de novo.
     */
    static boolean foraDaSprint(SquadMember m) {
        return m.getCapacityHoursPerDay() != null && m.getCapacityHoursPerDay() <= 0;
    }

    /** Quem lança horas nesta squad na sprint ativa (sem quem está com capacidade 0). */
    List<SquadMember> hoursRoster(String squadId) {
        return hoursRoster(squadId, false);
    }

    /** {@code incluirForaDaSprint}: a próxima sprint conta todo mundo, porque quem está fora agora pode voltar. */
    List<SquadMember> hoursRoster(String squadId, boolean incluirForaDaSprint) {
        List<SquadMember> out = new ArrayList<>();
        for (SquadMember m : nullSafe(memberRepository.findBySquadIdOrderByDisplayNameAsc(squadId))) {
            String acc = m.getJiraAccountId() == null ? "" : m.getJiraAccountId();
            if (acc.isBlank() || PersonIdentity.isSyntheticId(acc.toLowerCase(Locale.ROOT))) continue;
            // Quem não aponta horas em tarefa (PL, PO, SME, AM) não entra: a carga e as horas deles não dizem nada.
            if (SquadHoursService.NAO_LANCAM_HORAS.contains(RoleNames.canonical(m.getRole()))) continue;
            if (!incluirForaDaSprint && foraDaSprint(m)) continue;
            out.add(m);
        }
        return out;
    }

    // ----------------------------------------------------------------- conta pura

    static Cockpit compute(Inputs in) {
        List<LocalDate> days = sprintDays(in);
        int total = days.size();
        int elapsed = (int) days.stream().filter(d -> !d.isAfter(in.today())).count();
        int remaining = Math.max(0, total - elapsed);

        Map<String, Long> estimativas = HorasUnicas.estimativa(in.issues());
        double scopeH = hours(HorasUnicas.soma(estimativas));
        double doneH = hours(HorasUnicas.somaConcluidos(in.issues(), estimativas));

        Criterio previsao = previsao(in, scopeH, doneH, elapsed, total);
        List<Impedimento> imp = impedimentos(in);
        Criterio impedimentos = criterioImpedimentos(in, imp);
        ScopeChange change = scopeChange(in, scopeH);
        Criterio escopo = criterioEscopo(in, change, scopeH);
        Hours horas = horas(in, days);
        Criterio criterioHoras = criterioHoras(in, horas);
        Aging aging = aging(in);
        Criterio criterioAging = criterioAging(aging);

        List<Criterio> criterios = new ArrayList<>(List.of(previsao, impedimentos, escopo));
        if (in.leadership()) criterios.add(criterioHoras);
        criterios.add(criterioAging);

        List<Pessoa> pessoas = in.leadership() ? pessoas(in, days, elapsed) : List.of();
        Saude saude = saude(criterios, previsao, imp, pessoas, aging, in);

        return new Cockpit(in.squadId(), in.sprintId(), in.sprintNome(),
                in.sprintStart() == null ? null : in.sprintStart().toString(),
                in.sprintEnd() == null ? null : in.sprintEnd().toString(),
                elapsed, total, in.leadership(), saude, criterios, imp, pessoas,
                in.leadership() ? papeis(in, days) : List.of(),
                burnup(in, days, scopeH, doneH, elapsed, remaining), change.itens(), fechamento(in), planejamento(in, scopeH),
                Instant.now().toString());
    }

    /** Todas as ações (sem o corte de {@link #MAX_ACOES}), com as mesmas regras do Resumo. Usado pelo aviso diário. */
    static List<Acao> acoesDe(Inputs in) {
        List<LocalDate> days = sprintDays(in);
        int total = days.size();
        int elapsed = (int) days.stream().filter(d -> !d.isAfter(in.today())).count();
        Map<String, Long> estimativas = HorasUnicas.estimativa(in.issues());
        double scopeH = hours(HorasUnicas.soma(estimativas));
        double doneH = hours(HorasUnicas.somaConcluidos(in.issues(), estimativas));
        Criterio previsao = previsao(in, scopeH, doneH, elapsed, total);
        List<Impedimento> imp = impedimentos(in);
        Aging aging = aging(in);
        List<Criterio> criterios = new ArrayList<>(List.of(previsao, criterioImpedimentos(in, imp),
                criterioEscopo(in, scopeChange(in, scopeH), scopeH)));
        if (in.leadership()) criterios.add(criterioHoras(in, horas(in, days)));
        criterios.add(criterioAging(aging));
        List<Pessoa> pessoas = in.leadership() ? pessoas(in, days, elapsed) : List.of();
        return acoes(criterios, previsao, imp, pessoas, aging, in);
    }

    // ---- dias da sprint

    static List<LocalDate> sprintDays(Inputs in) {
        if (in.sprintStart() == null || in.sprintEnd() == null) return List.of();
        return SquadCalendarService.workingDays(in.sprintStart(), in.sprintEnd(), in.calendar());
    }

    // ---- 1) previsão de entrega

    /** Quanto do escopo sobra no ritmo de hoje: escopo - (entregue + ritmo × dias que faltam), em horas. */
    static double spillHours(double scopeH, double doneH, int elapsed, int remaining) {
        if (elapsed <= 0) return 0;
        double pace = doneH / elapsed;
        return Math.max(0, scopeH - (doneH + pace * remaining));
    }

    static Criterio previsao(Inputs in, double scopeH, double doneH, int elapsed, int total) {
        String limites = "até " + (int) SPILL_Y + "% no rumo · acima de " + (int) SPILL_R + "% crítico";
        if (total == 0 || scopeH <= 0) {
            return new Criterio("previsao", "Previsão de entrega", SEM_DADO, null, "h",
                    total == 0 ? "A sprint ainda não tem datas conhecidas." : "Os itens da sprint não têm estimativa.", null, limites);
        }
        int remaining = Math.max(0, total - elapsed);
        double spill = spillHours(scopeH, doneH, elapsed, remaining);
        double pct = scopeH == 0 ? 0 : spill * 100 / scopeH;
        String estado = pct <= SPILL_Y ? OK : pct <= SPILL_R ? ATENCAO : CRITICO;
        if ((double) elapsed / total < EARLY_PHASE && CRITICO.equals(estado)) estado = ATENCAO;

        Double variacao = null;
        SquadDailySnapshot prev = previousSnapshot(in);
        if (prev != null && prev.getScopeEstimateSec() != null && prev.getDoneEstimateSec() != null) {
            LocalDate pd = dateOf(prev.getSnapshotDate());
            if (pd != null) {
                int e0 = (int) sprintDays(in).stream().filter(d -> !d.isAfter(pd)).count();
                variacao = round1(spill - spillHours(hours(prev.getScopeEstimateSec()), hours(prev.getDoneEstimateSec()), e0, Math.max(0, total - e0)));
            }
        }
        String detalhe = spill <= 0 ? "No ritmo de hoje o escopo cabe na sprint."
                : "No ritmo de hoje (" + fmt(doneH / Math.max(1, elapsed)) + " h por dia útil), " + fmt(spill)
                + " h ficam para a próxima sprint, " + Math.round(pct) + "% do escopo.";
        return new Criterio("previsao", "Previsão de entrega", estado, round1(spill), "h", detalhe, variacao, limites);
    }

    private static SquadDailySnapshot previousSnapshot(Inputs in) {
        SquadDailySnapshot best = null;
        for (SquadDailySnapshot s : in.daily()) {
            LocalDate d = dateOf(s.getSnapshotDate());
            if (d == null || !d.isBefore(in.today())) continue;
            if (in.sprintId() != null && s.getSprintId() != null && !in.sprintId().equals(s.getSprintId())) continue;
            best = s;
        }
        return best;
    }

    // ---- 2) impedimentos

    static List<Impedimento> impedimentos(Inputs in) {
        Map<String, Instant> flaggedSince = new HashMap<>();
        for (Transition t : in.transitions()) {
            if (!SquadCockpitStore.FIELD_FLAGGED.equals(t.field())) continue;
            boolean on = t.toDisplay() != null && !t.toDisplay().isBlank();
            if (on) flaggedSince.put(t.jiraKey(), t.changedAt());
            else flaggedSince.remove(t.jiraKey());
        }
        List<Impedimento> out = new ArrayList<>();
        for (SquadIssueSnapshot s : in.issues()) {
            if ("done".equals(s.getStatusCategory())) continue;
            boolean flagged = Boolean.TRUE.equals(s.getFlagged());
            boolean blocked = s.getBlockedBy() != null && !s.getBlockedBy().isBlank();
            if (!flagged && !blocked) continue;
            Instant since = flaggedSince.get(s.getJiraKey());
            Integer age = since == null ? null : workingDaysSince(in, since);
            String motivo = flagged && blocked ? "Sinalizado no Jira e bloqueado por " + s.getBlockedBy()
                    : flagged ? "Sinalizado como impedimento no Jira" : "Bloqueado por " + s.getBlockedBy();
            out.add(new Impedimento(s.getJiraKey(), s.getTitle(), s.getAssigneeName(), motivo, age,
                    s.getEstimateSec() == null ? null : hours(s.getEstimateSec())));
        }
        out.sort(Comparator.comparing((Impedimento i) -> i.diasUteis() == null ? -1 : i.diasUteis()).reversed());
        return out;
    }

    static Criterio criterioImpedimentos(Inputs in, List<Impedimento> imp) {
        String limites = "até 1 dia útil no rumo · " + BLOCKER_AGE_R + " ou mais crítico";
        boolean known = in.issues().stream().anyMatch(s -> s.getFlagged() != null);
        if (!known && imp.isEmpty()) {
            return new Criterio("impedimentos", "Impedimentos", SEM_DADO, null, "itens",
                    "O Jira desta squad ainda não trouxe a Flag de impedimento: o próximo sync completo preenche.", null, limites);
        }
        int oldest = imp.stream().map(Impedimento::diasUteis).filter(java.util.Objects::nonNull).max(Integer::compare).orElse(0);
        String estado = imp.isEmpty() ? OK
                : (oldest >= BLOCKER_AGE_R || imp.size() >= BLOCKER_COUNT_R) ? CRITICO
                : (oldest >= BLOCKER_AGE_Y || imp.size() >= BLOCKER_COUNT_Y) ? ATENCAO : OK;
        Double variacao = null;
        SquadDailySnapshot prev = previousSnapshot(in);
        if (prev != null && prev.getFlaggedIssues() != null) variacao = (double) (imp.size() - prev.getFlaggedIssues());
        String detalhe = imp.isEmpty() ? "Nenhum item impedido."
                : imp.size() + (imp.size() == 1 ? " item impedido" : " itens impedidos")
                + (oldest > 0 ? ", o mais antigo há " + oldest + " dia(s) útil(eis)." : ".");
        return new Criterio("impedimentos", "Impedimentos", estado, (double) imp.size(), "itens", detalhe, variacao, limites);
    }

    // ---- 3) mudança de escopo

    record ScopeChange(double addedH, double removedH, List<MudancaEscopo> itens, boolean hasHistory) {}

    static ScopeChange scopeChange(Inputs in, double scopeH) {
        List<MudancaEscopo> out = new ArrayList<>();
        double added = 0, removed = 0;
        if (in.sprintId() == null || in.sprintStart() == null) return new ScopeChange(0, 0, out, in.hasHistory());
        Instant start = in.sprintStart().atStartOfDay(ZONE).toInstant();
        // História e subtarefas que se moveram juntas contam uma vez só.
        Map<String, SquadIssueSnapshot> movidos = new LinkedHashMap<>();
        for (Transition t : in.transitions()) {
            if (!SquadCockpitStore.FIELD_SPRINT.equals(t.field()) || t.changedAt().isBefore(start)) continue;
            if (containsId(t.toValue(), in.sprintId()) == containsId(t.fromValue(), in.sprintId())) continue;
            SquadIssueSnapshot s = in.byKey().get(t.jiraKey());
            if (s != null) movidos.put(t.jiraKey(), s);
        }
        Map<String, Long> estimativas = HorasUnicas.estimativa(movidos.values());
        for (Transition t : in.transitions()) {
            if (!SquadCockpitStore.FIELD_SPRINT.equals(t.field()) || t.changedAt().isBefore(start)) continue;
            boolean entered = containsId(t.toValue(), in.sprintId()) && !containsId(t.fromValue(), in.sprintId());
            boolean left = containsId(t.fromValue(), in.sprintId()) && !containsId(t.toValue(), in.sprintId());
            if (!entered && !left) continue;
            SquadIssueSnapshot s = in.byKey().get(t.jiraKey());
            double h = hours(estimativas.getOrDefault(t.jiraKey(), 0L));
            if (entered) added += h; else removed += h;
            out.add(new MudancaEscopo(t.changedAt().atZone(ZONE).toLocalDate().toString(), t.jiraKey(),
                    s == null ? null : s.getTitle(), entered ? "entrou" : "saiu", entered ? round1(h) : round1(-h)));
        }
        return new ScopeChange(round1(added), round1(removed), out, in.hasHistory());
    }

    static Criterio criterioEscopo(Inputs in, ScopeChange c, double scopeH) {
        String limites = "até " + (int) SCOPE_Y + "% no rumo · acima de " + (int) SCOPE_R + "% crítico";
        if (!c.hasHistory()) {
            return new Criterio("escopo", "Mudança de escopo", SEM_DADO, null, "%",
                    "O histórico de entradas e saídas da sprint começa no primeiro sync completo depois desta atualização.", null, limites);
        }
        double committed = scopeH - c.addedH() + c.removedH();
        if (committed <= 0) {
            return new Criterio("escopo", "Mudança de escopo", SEM_DADO, null, "%", "Sem estimativa no comprometido inicial.", null, limites);
        }
        double pct = (c.addedH() + c.removedH()) * 100 / committed;
        String estado = pct <= SCOPE_Y ? OK : pct <= SCOPE_R ? ATENCAO : CRITICO;
        String detalhe = "Entraram " + fmt(c.addedH()) + " h e saíram " + fmt(c.removedH()) + " h depois do início.";
        return new Criterio("escopo", "Mudança de escopo", estado, round1(pct), "%", detalhe, null, limites);
    }

    // ---- 4) horas lançadas (só liderança)

    record Hours(double logged, double expected, boolean ok) {}

    static Hours horas(Inputs in, List<LocalDate> days) {
        if (!in.leadership() || in.roster().isEmpty() || days.isEmpty() || in.horasLidas() == null) return new Hours(0, 0, false);
        double logged = 0, expected = 0;
        for (SquadMember m : in.roster()) {
            logged += loggedHours(in, m);
            expected += expectedHours(in, m, days);
        }
        return new Hours(logged, expected, expected > 0);
    }

    /** Horas que a pessoa lançou nos dias da sprint já lidos do Jira. */
    private static double loggedHours(Inputs in, SquadMember m) {
        if (in.horasLidas() == null) return 0;
        String acc = m.getJiraAccountId().toLowerCase(Locale.ROOT);
        double logged = 0;
        for (SquadWorklogDay w : in.worklogs()) {
            if (w.getAuthorId() == null || !acc.equals(w.getAuthorId().toLowerCase(Locale.ROOT))) continue;
            if (in.horasLidas().cobre(w.getWorkDay())) logged += w.getSeconds() / 3600.0;
        }
        return logged;
    }

    /** Horas esperadas nos mesmos dias de {@link #loggedHours}: comparar períodos diferentes acusaria quem lançou tudo. */
    private static double expectedHours(Inputs in, SquadMember m, List<LocalDate> days) {
        if (in.horasLidas() == null) return 0;
        double cap = m.getCapacityHoursPerDay() != null ? m.getCapacityHoursPerDay() : in.defaultCapacity();
        String acc = m.getJiraAccountId().toLowerCase(Locale.ROOT);
        int n = 0;
        for (LocalDate d : days) if (in.horasLidas().cobre(d) && !in.calendar().isAbsent(acc, d)) n++;
        return cap * n;
    }

    static Criterio criterioHoras(Inputs in, Hours h) {
        String limites = (int) HOURS_Y + "% ou mais no rumo · abaixo de " + (int) HOURS_R + "% crítico";
        if (!h.ok()) {
            String porque = in.horasLidas() == null
                    ? "As horas da sprint ainda não foram lidas do Jira. Elas entram a partir do segundo dia útil; o Acompanhamento atualiza a leitura."
                    : "Ninguém tem horas esperadas nos dias já lidos do Jira.";
            return new Criterio("horas", "Horas lançadas", SEM_DADO, null, "%", porque, null, limites);
        }
        double pct = h.logged() * 100 / h.expected();
        String estado = pct >= HOURS_Y ? OK : pct >= HOURS_R ? ATENCAO : CRITICO;
        return new Criterio("horas", "Horas lançadas", estado, round1(pct), "%",
                fmt(h.logged()) + " de " + fmt(h.expected()) + " h esperadas " + periodoLido(in) + ", já sem folgas e feriados.", null, limites);
    }

    private static final DateTimeFormatter DIA_MES = DateTimeFormatter.ofPattern("dd/MM");

    /** "até 11/12", ou "de 01/12 a 11/12" quando a leitura guardada não alcança o começo da sprint. */
    static String periodoLido(Inputs in) {
        HorasLidas l = in.horasLidas();
        if (l == null) return "";
        if (in.sprintStart() != null && l.de().isAfter(in.sprintStart())) return "de " + l.de().format(DIA_MES) + " a " + l.ate().format(DIA_MES);
        return "até " + l.ate().format(DIA_MES);
    }

    // ---- 5) itens parados além do normal

    record Aging(Double sleDays, List<SquadIssueSnapshot> over, Map<String, Integer> ageByKey) {}

    static Aging aging(Inputs in) {
        Map<String, Instant> firstStart = new HashMap<>();
        Map<String, Instant> lastStatusChange = new HashMap<>();
        for (Transition t : in.transitions()) {
            if (!SquadCockpitStore.FIELD_STATUS.equals(t.field())) continue;
            firstStart.putIfAbsent(t.jiraKey(), t.changedAt());
            lastStatusChange.put(t.jiraKey(), t.changedAt());
        }
        // Limite da squad: p85 do tempo entre o primeiro movimento e a conclusão, dos concluídos nos últimos 90 dias.
        List<Double> cycle = new ArrayList<>();
        Instant cutoff = in.today().minusDays(CYCLE_DAYS).atStartOfDay(ZONE).toInstant();
        for (SquadIssueSnapshot s : in.allIssues()) {
            if (!"done".equals(s.getStatusCategory())) continue;
            Instant end = instantOf(s.getResolutionDate());
            Instant start = firstStart.get(s.getJiraKey());
            if (end == null || start == null || end.isBefore(cutoff) || end.isBefore(start)) continue;
            cycle.add((double) workingDaysBetween(in, start, end));
        }
        Double sle = cycle.size() >= MIN_CYCLE_SAMPLES ? percentile(cycle, 0.85) : null;
        Map<String, Integer> ages = new HashMap<>();
        List<SquadIssueSnapshot> over = new ArrayList<>();
        for (SquadIssueSnapshot s : in.issues()) {
            if (!"indeterminate".equals(s.getStatusCategory())) continue;
            Instant since = lastStatusChange.get(s.getJiraKey());
            if (since == null) continue;
            int age = workingDaysSince(in, since);
            ages.put(s.getJiraKey(), age);
            if (sle != null && age > sle) over.add(s);
        }
        over.sort(Comparator.comparing((SquadIssueSnapshot s) -> ages.getOrDefault(s.getJiraKey(), 0)).reversed());
        return new Aging(sle, over, ages);
    }

    static Criterio criterioAging(Aging a) {
        if (a.sleDays() == null) {
            return new Criterio("parados", "Parados além do normal", SEM_DADO, null, "itens",
                    "Precisa de " + MIN_CYCLE_SAMPLES + " itens concluídos nos últimos " + CYCLE_DAYS
                            + " dias, com histórico, para saber o que é normal nesta squad.", null, "limite calculado do histórico da squad");
        }
        int n = a.over().size();
        String estado = n >= AGING_R ? CRITICO : n >= AGING_Y ? ATENCAO : OK;
        String limites = "limite da squad: " + fmt(a.sleDays()) + " dias úteis (85% dos itens terminam antes)";
        return new Criterio("parados", "Parados além do normal", estado, (double) n, "itens",
                n == 0 ? "Nenhum item em andamento passou do normal." : n + (n == 1 ? " item passou" : " itens passaram")
                        + " de " + fmt(a.sleDays()) + " dias úteis em andamento.", null, limites);
    }

    // ---- pessoas (só liderança)

    /** Soma por papel (nome canônico) as pessoas que lançam horas: horas, itens por situação e carga do que resta. */
    static List<PapelResumo> papeis(Inputs in, List<LocalDate> days) {
        List<LocalDate> left = days.stream().filter(d -> !d.isBefore(in.today())).toList(); // hoje também conta
        Map<String, Long> estimativas = HorasUnicas.estimativa(in.issues()), restantes = HorasUnicas.restante(in.issues());
        Map<String, double[]> acc = new LinkedHashMap<>();   // 0 lançadas, 1 esperadas, 2 estimadas, 3 restantes, 4 disponíveis (h)
        Map<String, int[]> cnt = new LinkedHashMap<>();       // 0 pessoas, 1 concluídos, 2 em andamento, 3 a fazer
        for (SquadMember m : in.roster()) {
            String papel = RoleNames.canonical(m.getRole());
            String who = m.getJiraAccountId().toLowerCase(Locale.ROOT);
            double[] a = acc.computeIfAbsent(papel, k -> new double[5]);
            int[] c = cnt.computeIfAbsent(papel, k -> new int[4]);
            c[0]++;
            a[0] += loggedHours(in, m);
            a[1] += expectedHours(in, m, days);
            for (SquadIssueSnapshot s : in.issues()) {
                if (s.getAssigneeId() == null || !who.equals(s.getAssigneeId().toLowerCase(Locale.ROOT))) continue;
                Long est = estimativas.get(s.getJiraKey());
                if (est != null) a[2] += hours(est);
                if ("done".equals(s.getStatusCategory())) {
                    c[1]++;
                    continue;
                }
                Long rem = restantes.get(s.getJiraKey());
                if (rem != null) a[3] += hours(rem);
                if ("indeterminate".equals(s.getStatusCategory())) c[2]++; else c[3]++;
            }
            double cap = m.getCapacityHoursPerDay() != null ? m.getCapacityHoursPerDay() : in.defaultCapacity();
            int freeDays = 0;
            for (LocalDate d : left) if (!in.calendar().isAbsent(who, d)) freeDays++;
            a[4] += cap * freeDays;
        }
        List<PapelResumo> out = new ArrayList<>();
        for (Map.Entry<String, double[]> e : acc.entrySet()) {
            double[] a = e.getValue();
            int[] c = cnt.get(e.getKey());
            boolean lidas = in.horasLidas() != null;
            out.add(new PapelResumo(e.getKey(), c[0], lidas ? round1(a[0]) : null, lidas ? round1(a[1]) : null,
                    a[1] > 0 ? round1(a[0] * 100 / a[1]) : null, c[1], c[2], c[3], round1(a[2]), round1(a[3]),
                    a[4] > 0 ? round1(a[3] * 100 / a[4]) : null));
        }
        return out;
    }

    static List<Pessoa> pessoas(Inputs in, List<LocalDate> days, int elapsed) {
        List<Pessoa> out = new ArrayList<>();
        Map<String, Long> estimativas = HorasUnicas.estimativa(in.issues()), restantes = HorasUnicas.restante(in.issues());
        List<LocalDate> left = days.stream().filter(d -> !d.isBefore(in.today())).toList(); // hoje também conta
        for (SquadMember m : in.roster()) {
            String acc = m.getJiraAccountId().toLowerCase(Locale.ROOT);
            boolean lidas = in.horasLidas() != null;
            Double logged = lidas ? round1(loggedHours(in, m)) : null;
            Double expected = lidas ? round1(expectedHours(in, m, days)) : null;
            double remainingH = 0, estimatedH = 0;
            int wip = 0, done = 0, todo = 0;
            for (SquadIssueSnapshot s : in.issues()) {
                if (s.getAssigneeId() == null || !acc.equals(s.getAssigneeId().toLowerCase(Locale.ROOT))) continue;
                Long est = estimativas.get(s.getJiraKey());
                if (est != null) estimatedH += hours(est);
                if ("done".equals(s.getStatusCategory())) {
                    done++;
                    continue;
                }
                Long rem = restantes.get(s.getJiraKey());
                if (rem != null) remainingH += hours(rem);
                if ("indeterminate".equals(s.getStatusCategory())) wip++; else todo++;
            }
            double cap = m.getCapacityHoursPerDay() != null ? m.getCapacityHoursPerDay() : in.defaultCapacity();
            int freeDays = 0;
            for (LocalDate d : left) if (!in.calendar().isAbsent(acc, d)) freeDays++;
            Double load = freeDays == 0 ? null : remainingH * 100 / (cap * freeDays);
            String sinal = load == null ? null : load > LOAD_OVER ? "sobrecarga" : load > LOAD_HIGH ? "carga alta" : load < LOAD_FREE ? "folga" : null;
            out.add(new Pessoa(m.getDisplayName(), RoleNames.canonical(m.getRole()), logged, expected,
                    load == null ? null : round1(load), wip, sinal, m.getJiraAccountId(), done, todo, round1(estimatedH), round1(remainingH)));
        }
        return out;
    }

    // ---- burnup

    static Burnup burnup(Inputs in, List<LocalDate> days, double scopeH, double doneH, int elapsed, int remaining) {
        List<PontoBurnup> pts = new ArrayList<>();
        for (SquadDailySnapshot s : in.daily()) {
            LocalDate d = dateOf(s.getSnapshotDate());
            if (d == null || s.getScopeEstimateSec() == null) continue;
            if (in.sprintId() != null && !in.sprintId().equals(s.getSprintId())) continue;
            pts.add(new PontoBurnup(d.toString(), hours(s.getScopeEstimateSec()),
                    s.getDoneEstimateSec() == null ? null : hours(s.getDoneEstimateSec())));
        }
        Double initial = pts.isEmpty() ? null : pts.get(0).escopoH();
        Double projection = elapsed <= 0 ? null : round1(doneH + (doneH / elapsed) * remaining);
        String leitura = pts.size() < 2 ? "O gráfico começa a ser montado a cada sync diário; ainda há poucos dias guardados."
                : projection != null && projection < scopeH
                ? "No ritmo de hoje a sprint fecha com " + fmt(projection) + " h de " + fmt(scopeH) + " h de escopo."
                : "No ritmo de hoje o escopo inteiro cabe na sprint.";
        return new Burnup(pts, days.stream().map(LocalDate::toString).toList(), initial, projection, leitura);
    }

    // ---- fechamento anterior

    static Fechamento fechamento(Inputs in) {
        if (in.closeItems().isEmpty()) return null;
        CloseItem first = in.closeItems().get(0);
        List<ItemAberto> itens = new ArrayList<>();
        for (CloseItem c : in.closeItems()) {
            SquadIssueSnapshot now = in.byKey().get(c.jiraKey());
            itens.add(new ItemAberto(c.jiraKey(), c.title(), c.assigneeName(), c.status(),
                    now == null ? null : "done".equals(now.getStatusCategory()) ? "Concluído" : now.getStatus()));
        }
        return new Fechamento(first.sprintId(), first.closedAt().atZone(ZONE).toLocalDate().toString(), itens);
    }

    // ---- planejamento (da foto diária de cada sprint já fechada)

    static Planejamento planejamento(Inputs in, double scopeH) {
        Map<String, List<SquadDailySnapshot>> bySprint = new java.util.LinkedHashMap<>();
        for (SquadDailySnapshot s : in.daily()) {
            if (s.getSprintId() == null || s.getScopeEstimateSec() == null || s.getDoneEstimateSec() == null) continue;
            if (s.getSprintId().equals(in.sprintId())) continue;
            bySprint.computeIfAbsent(s.getSprintId(), k -> new ArrayList<>()).add(s);
        }
        List<double[]> closed = new ArrayList<>(); // {comprometido, entregue}
        for (List<SquadDailySnapshot> list : bySprint.values()) {
            double committed = hours(list.get(0).getScopeEstimateSec());
            double done = hours(list.get(list.size() - 1).getDoneEstimateSec());
            if (committed > 0) closed.add(new double[] {committed, done});
        }
        if (closed.isEmpty()) {
            return new Planejamento(SEM_DADO, null, null, null, 0,
                    "Precisa de ao menos uma sprint fechada com a foto diária em horas, que começa a ser guardada agora.");
        }
        List<double[]> last5 = closed.subList(Math.max(0, closed.size() - 5), closed.size());
        List<double[]> last3 = closed.subList(Math.max(0, closed.size() - 3), closed.size());
        double velocity = last3.stream().mapToDouble(a -> a[1]).average().orElse(0);
        double predict = last5.stream().mapToDouble(a -> Math.min(1, a[1] / a[0])).average().orElse(0) * 100;
        Double ratio = velocity > 0 ? scopeH * 100 / velocity : null;
        return new Planejamento(OK, round1(velocity), ratio == null ? null : round1(ratio), round1(predict), closed.size(),
                "Média das últimas " + last3.size() + " sprints fechadas; previsibilidade das últimas " + last5.size() + ".");
    }

    // ---- saúde e ações

    static Saude saude(List<Criterio> criterios, Criterio previsao, List<Impedimento> imp, List<Pessoa> pessoas,
                       Aging aging, Inputs in) {
        long crit = criterios.stream().filter(c -> CRITICO.equals(c.estado())).count();
        boolean anyAttention = criterios.stream().anyMatch(c -> ATENCAO.equals(c.estado()) || CRITICO.equals(c.estado()));
        boolean anyData = criterios.stream().anyMatch(c -> !SEM_DADO.equals(c.estado()));
        String estado;
        Criterio imped = criterios.stream().filter(c -> "impedimentos".equals(c.id())).findFirst().orElse(null);
        if (!anyData) estado = SEM_DADO;
        else if (CRITICO.equals(previsao.estado()) || (imped != null && CRITICO.equals(imped.estado())) || crit >= 2) estado = CRITICO;
        else estado = anyAttention ? ATENCAO : OK;

        List<String> diag = new ArrayList<>();
        for (Criterio c : criterios) {
            if (OK.equals(c.estado()) || SEM_DADO.equals(c.estado())) continue;
            diag.add(c.titulo() + ": " + c.detalhe());
        }
        long semDado = criterios.stream().filter(c -> SEM_DADO.equals(c.estado())).count();
        if (semDado > 0) diag.add(semDado == 1 ? "1 critério ainda não tem dado e não entra no veredito."
                : semDado + " critérios ainda não têm dado e não entram no veredito.");

        List<Acao> acoes = acoes(criterios, previsao, imp, pessoas, aging, in);
        String titulo = switch (estado) {
            case CRITICO -> "A sprint precisa de decisão hoje";
            case ATENCAO -> "A sprint pede atenção";
            case OK -> "A sprint está no rumo";
            default -> "Ainda não há dado para um veredito";
        };
        int ocultas = Math.max(0, acoes.size() - MAX_ACOES);
        return new Saude(estado, titulo, diag, ocultas > 0 ? List.copyOf(acoes.subList(0, MAX_ACOES)) : acoes, ocultas);
    }

    /**
     * Todas as ações, na ordem de urgência: impedimentos, sobra de horas, escopo que entrou, itens parados, carga,
     * itens sem dono ou sem estimativa, outras discrepâncias e horas lançadas. Cada impedimento e cada item parado é uma
     * ação. Sem dono, sem estimativa e discrepâncias só para a liderança (a lista de discrepâncias é dela).
     */
    static List<Acao> acoes(List<Criterio> criterios, Criterio previsao, List<Impedimento> imp, List<Pessoa> pessoas, Aging aging, Inputs in) {
        List<Acao> acoes = new ArrayList<>();
        for (Impedimento i : imp) {
            acoes.add(new Acao("impedimento:" + i.chave(), "Escalar o " + i.chave() + " e destravar o item",
                    i.motivo() + (i.diasUteis() != null ? "; parado há " + diasUteis(i.diasUteis()) : "")
                            + (i.horas() != null ? "; segura " + fmt(i.horas()) + " h do escopo" : "") + ".", "Agile Master", null));
        }
        if (previsao.valor() != null && previsao.valor() > 0 && !OK.equals(previsao.estado())) {
            acoes.add(new Acao("previsao", "Negociar a saída de cerca de " + Math.round(previsao.valor()) + " h antes de aceitar novas entradas",
                    previsao.detalhe(), "Product Owner", null));
        }
        Criterio escopo = criterio(criterios, "escopo");
        if (escopo != null && (ATENCAO.equals(escopo.estado()) || CRITICO.equals(escopo.estado()))) {
            acoes.add(new Acao("escopo", "Rever o que entrou depois do planejamento", escopo.detalhe(), "Product Owner", null));
        }
        for (SquadIssueSnapshot s : aging.over()) {
            acoes.add(new Acao("parado:" + s.getJiraKey(), "Terminar o " + s.getJiraKey() + " antes de puxar item novo",
                    "Em andamento há " + diasUteis(aging.ageByKey().getOrDefault(s.getJiraKey(), 0)) + ", acima do normal da squad.",
                    s.getAssigneeName() == null ? "Time" : s.getAssigneeName(), null));
        }
        for (Pessoa p : pessoas) {
            if ("sobrecarga".equals(p.sinal()) || "carga alta".equals(p.sinal())) {
                acoes.add(new Acao("carga:" + (p.contaId() != null ? p.contaId() : p.nome()), "Redistribuir trabalho de " + p.nome(),
                        "Carga de " + Math.round(p.cargaPercentual()) + "% da capacidade nos dias que restam e " + p.emAndamento()
                                + (p.emAndamento() == 1 ? " item em andamento." : " itens em andamento."), "Tech Lead", null));
            }
        }
        if (in.leadership()) {
            Map<String, List<String>> porTipo = new java.util.LinkedHashMap<>();
            for (SquadDiscrepanciasService.Item d : SquadDiscrepanciasService.detectar(in)) {
                List<String> chaves = porTipo.computeIfAbsent(d.tipo(), k -> new ArrayList<>());
                if (!chaves.contains(d.chave())) chaves.add(d.chave());
            }
            List<String> semDono = porTipo.getOrDefault(SquadDiscrepanciasService.SEM_RESPONSAVEL, List.of());
            if (!semDono.isEmpty()) {
                acoes.add(new Acao("sem-responsavel", semDono.size() == 1 ? "Definir quem cuida do " + semDono.get(0)
                        : "Definir quem cuida de " + semDono.size() + " itens em andamento",
                        "Em andamento e sem responsável no Jira: " + chaves(semDono) + ".", "Agile Master",
                        LINK_DISCREPANCIAS + "&tipo=" + SquadDiscrepanciasService.SEM_RESPONSAVEL));
            }
            List<String> semEst = porTipo.getOrDefault(SquadDiscrepanciasService.SEM_ESTIMATIVA, List.of());
            if (!semEst.isEmpty()) {
                acoes.add(new Acao("sem-estimativa", semEst.size() == 1 ? "Estimar o " + semEst.get(0)
                        : "Estimar " + semEst.size() + " itens da sprint",
                        "Sem estimativa de horas a previsão e a capacidade ficam erradas: " + chaves(semEst) + ".", "Tech Lead",
                        LINK_DISCREPANCIAS + "&tipo=" + SquadDiscrepanciasService.SEM_ESTIMATIVA));
            }
            // Parado, sem dono e sem estimativa já viraram ações acima; aqui só o que sobra.
            Set<String> outras = new java.util.LinkedHashSet<>();
            outras.addAll(porTipo.getOrDefault(SquadDiscrepanciasService.ATRASADO_PARA_INICIAR, List.of()));
            outras.addAll(porTipo.getOrDefault(SquadDiscrepanciasService.HORAS_ACIMA_DO_ESTIMADO, List.of()));
            if (!outras.isEmpty()) {
                int atrasados = porTipo.getOrDefault(SquadDiscrepanciasService.ATRASADO_PARA_INICIAR, List.of()).size();
                int acima = porTipo.getOrDefault(SquadDiscrepanciasService.HORAS_ACIMA_DO_ESTIMADO, List.of()).size();
                List<String> partes = new ArrayList<>();
                if (atrasados > 0) partes.add(atrasados + (atrasados == 1 ? " atrasado para iniciar" : " atrasados para iniciar"));
                if (acima > 0) partes.add(acima + " com horas acima do estimado");
                acoes.add(new Acao("discrepancias", "Conferir " + (outras.size() == 1 ? "1 item com discrepância" : outras.size() + " itens com discrepância"),
                        String.join(" e ", partes) + ": " + chaves(new ArrayList<>(outras)) + ".", "Agile Master", LINK_DISCREPANCIAS));
            }
        }
        Criterio horas = criterio(criterios, "horas");
        if (horas != null && !OK.equals(horas.estado()) && !SEM_DADO.equals(horas.estado())) {
            acoes.add(new Acao("horas", "Conferir os lançamentos de horas", horas.detalhe(), "Agile Master", null));
        }
        return acoes;
    }

    private static Criterio criterio(List<Criterio> criterios, String id) {
        return criterios.stream().filter(c -> id.equals(c.id())).findFirst().orElse(null);
    }

    static String diasUteis(int n) {
        return n + (n == 1 ? " dia útil" : " dias úteis");
    }

    /** Até 3 chaves e "e mais N". */
    static String chaves(List<String> ks) {
        String base = String.join(", ", ks.subList(0, Math.min(3, ks.size())));
        return ks.size() > 3 ? base + " e mais " + (ks.size() - 3) : base;
    }

    // ----------------------------------------------------------------- utilidades


    static double hours(long seconds) {
        return Math.round(seconds / 360.0) / 10.0;
    }

    static double round1(double v) {
        return Math.round(v * 10.0) / 10.0;
    }

    static String fmt(double v) {
        double r = round1(v);
        return r == Math.floor(r) ? String.valueOf((long) r) : String.valueOf(r).replace('.', ',');
    }

    static boolean containsId(String csv, String id) {
        if (csv == null || id == null) return false;
        for (String p : csv.split("[,\\s]+")) if (id.equals(p.trim())) return true;
        return false;
    }

    static LocalDate dateOf(String s) {
        if (s == null || s.isBlank()) return null;
        try {
            return LocalDate.parse(s.length() >= 10 ? s.substring(0, 10) : s);
        } catch (RuntimeException e) {
            return null;
        }
    }

    static Instant instantOf(String s) {
        if (s == null || s.isBlank()) return null;
        try {
            return OffsetDateTime.parse(s, JIRA_DATETIME).toInstant();
        } catch (RuntimeException ignored) {
            // cai nos formatos ISO
        }
        try {
            return OffsetDateTime.parse(s).toInstant();
        } catch (RuntimeException ignored) {
            // idem
        }
        try {
            return Instant.parse(s);
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** Dias úteis passados até hoje: o que mudou ontem (dia útil) tem 1 dia, o que mudou hoje tem 0. */
    static int workingDaysSince(Inputs in, Instant since) {
        return workingDaysBetween(in, since, in.today().atStartOfDay(ZONE).toInstant());
    }

    /** Dias úteis inteiros entre dois instantes (feriados da squad não contam). */
    static int workingDaysBetween(Inputs in, Instant from, Instant to) {
        LocalDate a = from.atZone(ZONE).toLocalDate();
        LocalDate b = to.atZone(ZONE).toLocalDate();
        int n = 0;
        for (LocalDate d = a.plusDays(1); !d.isAfter(b); d = d.plusDays(1)) {
            if (SquadHoursService.isBusinessDay(d) && !in.calendar().isHoliday(d)) n++;
        }
        return n;
    }

    static Double percentile(List<Double> values, double p) {
        List<Double> sorted = new ArrayList<>(values);
        java.util.Collections.sort(sorted);
        int idx = (int) Math.ceil(p * sorted.size()) - 1;
        return sorted.get(Math.max(0, Math.min(sorted.size() - 1, idx)));
    }

    private static <T> List<T> nullSafe(List<T> l) {
        return l == null ? List.of() : l;
    }
}

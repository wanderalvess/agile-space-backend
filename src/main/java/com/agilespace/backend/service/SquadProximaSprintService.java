package com.agilespace.backend.service;

import com.agilespace.backend.domain.Squad;
import com.agilespace.backend.domain.SquadMember;
import com.agilespace.backend.domain.UserJiraConfig;
import com.agilespace.backend.dto.JiraSearchRequest;
import com.agilespace.backend.dto.SprintPlanDtos.NextSprintView;
import com.agilespace.backend.repository.SquadMemberRepository;
import com.agilespace.backend.repository.UserJiraConfigRepository;
import com.agilespace.backend.service.sprintplan.SprintPlanJiraService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * "Próxima sprint": as horas alocadas por papel (Developer, QA...) e por pessoa nas issues da próxima sprint do quadro
 * no Jira, sem esperar a sprint começar. Só leitura e só da liderança. A sprint e as issues vêm do Jira na hora, com o
 * token da própria pessoa; a conta é pura ({@link #calcular}) e usa a estimativa original PRÓPRIA de cada issue (a mesma
 * que o cockpit da sprint ativa usa), então pai e subtarefa não se somam duas vezes. Issue sem estimativa é contada à
 * parte, nunca como zero escondido. Cada pessoa que lança horas aparece com a capacidade dela na sprint (horas por dia
 * x dias úteis do período, sem feriados e sem as ausências cadastradas) contra as horas alocadas: é isso que diz se o que
 * foi estimado cabe nas pessoas. Sem datas da sprint no Jira não há capacidade, e a tela diz isso em vez de inventar.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class SquadProximaSprintService {

    private static final int PAGE = 100;
    private static final int MAX_PAGES = 5;
    private static final List<String> FIELDS = List.of("summary", "issuetype", "status", "assignee", "timeoriginalestimate");
    private static final double DEFAULT_CAPACITY = 6.0;
    static final String SEM_RESPONSAVEL = "Sem responsável";

    private final SprintPlanJiraService nextSprintService;
    private final JiraService jiraService;
    private final SquadService squadService;
    private final SquadMemberRepository memberRepository;
    private final SquadCalendarService calendarService;
    private final SquadCockpitService cockpit;
    private final SquadCapacityService capacityService;
    private final UserJiraConfigRepository userJiraConfigRepository;
    private final ObjectMapper objectMapper;

    // ---------------------------------------------------------------- resposta

    public record Sprint(String id, String nome, String inicio, String fim, String objetivo) {}

    /** {@code capacidadeH} e {@code cargaPct} são {@code null} para quem não tem capacidade (sem datas ou fora do time). */
    public record Pessoa(String nome, double horas, int itens, Double capacidadeH, Double cargaPct, String sinal, CapDetalhe cap) {}

    /**
     * De onde veio a capacidade: {@code informada} (a liderança preencheu dias e horas para esta sprint), {@code herdada}
     * (veio de uma sprint anterior) ou {@code calculada} (horas por dia x dias úteis do período, sem ausências).
     */
    public record CapDetalhe(String contaId, String origem, Integer diasCodTeste, Integer diasRegressivo, Double horasPorDia) {}

    public record Papel(String papel, int pessoas, double horas, int itens, int semEstimativa, Double capacidadeH,
                        Double cargaPct, List<Pessoa> detalhe) {}

    public record Item(String chave, String titulo, String tipo, String status, boolean concluido, String responsavel,
                       String papel, Double horas) {}

    public record Resultado(boolean encontrada, Sprint sprint, double horasTotais, int itensTotais, int itensSemEstimativa,
                            int itensSemResponsavel, Double capacidadeH, Double cargaPct, Integer diasUteis, List<Papel> papeis,
                            List<Item> itens, boolean truncado) {}

    /** Issue como veio do Jira, já reduzida ao que a conta usa. */
    record Entrada(String chave, String titulo, String tipo, String status, boolean concluido, String contaId, String contaNome,
                   Long estimativaSec) {}

    // ----------------------------------------------------------------- carregar

    public Resultado carregar(String squadId, String userId) {
        NextSprintView next = nextSprintService.nextSprint(squadId, userId);
        if (!next.found()) return new Resultado(false, null, 0, 0, 0, 0, null, null, null, List.of(), List.of(), false);

        Squad squad = squadService.getSquad(squadId).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Squad sem configuração."));
        UserJiraConfig cfg = userJiraConfigRepository.findById(userId).orElseThrow(
                () -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "Configure seu Token de Acesso do Jira em Conexão Jira."));
        String domain = cfg.getDomain() != null && !cfg.getDomain().isBlank() ? cfg.getDomain() : squad.getJiraDomain();

        List<Entrada> entradas = new ArrayList<>();
        boolean truncado = false;
        for (int page = 0; page < MAX_PAGES; page++) {
            JiraSearchRequest req = new JiraSearchRequest();
            req.setDomain(domain);
            req.setToken(cfg.getToken());
            req.setJql("sprint = " + Long.parseLong(next.jiraSprintId()) + " ORDER BY key ASC");
            req.setFields(FIELDS);
            req.setMaxResults(PAGE);
            req.setStartAt(page * PAGE);
            JsonNode root = buscar(req);
            JsonNode issues = root.path("issues");
            for (JsonNode i : issues) entradas.add(ler(i));
            int total = root.path("total").asInt(0);
            if ((page + 1) * PAGE >= total) break;
            if (page == MAX_PAGES - 1) truncado = true;
        }
        Sprint sprint = new Sprint(next.jiraSprintId(), next.name(), next.startDate(), next.endDate(), next.goal());
        List<SquadMember> membros = memberRepository.findBySquadIdOrderByDisplayNameAsc(squadId);
        Capacidade cap = capacidade(squad, squadId, sprint, cockpit.hoursRoster(squadId, true));
        return calcular(sprint, entradas, membros, cap, truncado);
    }

    /** Capacidade de cada pessoa que lança horas no período da sprint; vazia sem datas válidas. */
    private Capacidade capacidade(Squad squad, String squadId, Sprint sprint, List<SquadMember> lancam) {
        LocalDate ini = dia(sprint.inicio());
        LocalDate fim = dia(sprint.fim());
        if (ini == null || fim == null || fim.isBefore(ini)) return Capacidade.vazia();
        double padrao = squad.getDefaultDailyCapacityHours() != null ? squad.getDefaultDailyCapacityHours() : DEFAULT_CAPACITY;
        SquadCalendarService.Calendar cal = calendarService.forSquad(squadId, ini, fim);
        Map<String, SquadCapacityService.ResolvedPersonConfig> configs = new LinkedHashMap<>();
        capacityService.resolveAll(squadId, sprint.id(), lancam).forEach((conta, c) -> configs.put(conta.toLowerCase(Locale.ROOT), c));
        return capacidade(lancam, SquadCalendarService.workingDays(ini, fim, cal), cal, padrao, configs);
    }

    private JsonNode buscar(JiraSearchRequest req) {
        ResponseEntity<String> resp;
        try {
            resp = jiraService.searchIssues(req);
        } catch (RuntimeException e) {
            log.warn("[proxima-sprint] falha ao consultar o Jira: {}", e.getClass().getSimpleName());
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Não foi possível consultar o Jira agora. Tente de novo.");
        }
        if (resp == null || !resp.getStatusCode().is2xxSuccessful() || resp.getBody() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "O Jira não respondeu com as issues da próxima sprint.");
        }
        try {
            return objectMapper.readTree(resp.getBody());
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Resposta inesperada do Jira.");
        }
    }

    private static Entrada ler(JsonNode issue) {
        JsonNode f = issue.path("fields");
        JsonNode est = f.path("timeoriginalestimate");
        return new Entrada(issue.path("key").asText(""), f.path("summary").asText(""), f.path("issuetype").path("name").asText(""),
                f.path("status").path("name").asText(""), "done".equals(f.path("status").path("statusCategory").path("key").asText("")),
                f.path("assignee").path("accountId").asText(f.path("assignee").path("name").asText("")),
                f.path("assignee").path("displayName").asText(""), est.isNumber() ? est.asLong() : null);
    }

    // ----------------------------------------------------------------- conta pura

    /** Capacidade em horas por conta (minúscula) e dias úteis do período; {@code porConta} vazio = sem capacidade. */
    record Capacidade(Map<String, Double> porConta, Map<String, SquadMember> pessoas, Integer diasUteis, Map<String, CapDetalhe> detalhes) {
        static Capacidade vazia() { return new Capacidade(Map.of(), Map.of(), null, Map.of()); }
    }

    static Capacidade capacidade(List<SquadMember> lancam, List<LocalDate> diasUteis, SquadCalendarService.Calendar cal, double padraoPorDia) {
        return capacidade(lancam, diasUteis, cal, padraoPorDia, Map.of());
    }

    /**
     * Quem tem dias preenchidos (codificação/teste + regressivo) para a sprint, ou herdados de uma anterior, usa
     * {@code (dias) x horas por dia}, como na planilha da liderança. Sem dias, calcula pelo calendário.
     */
    static Capacidade capacidade(List<SquadMember> lancam, List<LocalDate> diasUteis, SquadCalendarService.Calendar cal, double padraoPorDia,
                                 Map<String, SquadCapacityService.ResolvedPersonConfig> configs) {
        Map<String, Double> horas = new LinkedHashMap<>();
        Map<String, SquadMember> quem = new LinkedHashMap<>();
        Map<String, CapDetalhe> detalhes = new LinkedHashMap<>();
        for (SquadMember m : lancam) {
            String acc = m.getJiraAccountId().toLowerCase(Locale.ROOT);
            SquadCapacityService.ResolvedPersonConfig c = configs.get(acc);
            if (c != null && c.diasCodificacaoTeste() + c.diasRegressivo() > 0) {
                boolean herdada = c.diasCodificacaoTesteInherited() || c.diasRegressivoInherited();
                horas.put(acc, round1(c.capacityHours()));
                detalhes.put(acc, new CapDetalhe(m.getJiraAccountId(), herdada ? "herdada" : "informada",
                        c.diasCodificacaoTeste(), c.diasRegressivo(), c.horasProdutivas()));
            } else {
                double porDia = m.getCapacityHoursPerDay() != null ? m.getCapacityHoursPerDay() : padraoPorDia;
                int livres = 0;
                for (LocalDate d : diasUteis) if (!cal.isAbsent(acc, d)) livres++;
                horas.put(acc, round1(porDia * livres));
                detalhes.put(acc, new CapDetalhe(m.getJiraAccountId(), "calculada", null, null, porDia));
            }
            quem.put(acc, m);
        }
        return new Capacidade(horas, quem, diasUteis.size(), detalhes);
    }

    /** Guarda o que a liderança preencheu para a pessoa nesta sprint (dias e horas por dia); valida como o Sprint Planner. */
    public void salvarCapacidade(String squadId, String sprintId, String contaId, Integer diasCodTeste, Integer diasRegressivo, Double horasPorDia) {
        if (sprintId == null || !sprintId.matches("\\d{1,12}")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Sprint inválida.");
        }
        if (contaId == null || contaId.isBlank()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Pessoa inválida.");
        String conta = memberRepository.findBySquadIdOrderByDisplayNameAsc(squadId).stream()
                .map(SquadMember::getJiraAccountId).filter(contaId::equalsIgnoreCase).findFirst().orElse(null);
        boolean doTime = conta != null;
        if (!doTime) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Essa pessoa não é do time da squad.");
        com.agilespace.backend.domain.SquadPersonConfig upd = new com.agilespace.backend.domain.SquadPersonConfig();
        upd.setDiasCodificacaoTeste(diasCodTeste);
        upd.setDiasRegressivo(diasRegressivo);
        upd.setHorasProdutivas(horasPorDia);
        // Grava com a grafia do roster: é com ela que a capacidade é lida.
        capacityService.save(squadId, conta, sprintId, upd);
    }

    static LocalDate dia(String iso) {
        try {
            return iso == null || iso.length() < 10 ? null : LocalDate.parse(iso.substring(0, 10));
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** Carga = alocadas sobre a capacidade; acima de 100% não cabe, acima de 120% é sobrecarga, abaixo de 60% sobra espaço. */
    static String sinal(double carga) {
        return carga > 120 ? "sobrecarga" : carga > 100 ? "acima da capacidade" : carga < 60 ? "folga" : null;
    }

    static Resultado calcular(Sprint sprint, List<Entrada> entradas, List<SquadMember> roster, Capacidade cap, boolean truncado) {
        Map<String, SquadMember> porConta = new LinkedHashMap<>();
        for (SquadMember m : roster) {
            if (m.getJiraAccountId() != null && !m.getJiraAccountId().isBlank()) porConta.put(m.getJiraAccountId().toLowerCase(Locale.ROOT), m);
        }
        // As pessoas são separadas pela conta do Jira: duas com o mesmo nome não podem virar uma linha só.
        Map<String, String> nomeDe = new LinkedHashMap<>();
        Map<String, Map<String, double[]>> acc = new LinkedHashMap<>();   // papel -> pessoa -> [horas, itens, semEstimativa, capacidade, temCapacidade]
        for (Map.Entry<String, SquadMember> e : cap.pessoas().entrySet()) {
            SquadMember m = e.getValue();
            double[] a = acc.computeIfAbsent(RoleNames.canonical(m.getRole()), k -> new LinkedHashMap<>())
                    .computeIfAbsent(e.getKey(), k -> new double[5]);
            a[3] = cap.porConta().get(e.getKey());
            a[4] = 1;
            nomeDe.put(e.getKey(), m.getDisplayName() == null ? "Pessoa do time" : m.getDisplayName());
        }
        List<Item> itens = new ArrayList<>();
        double total = 0;
        int semEst = 0, semResp = 0;
        for (Entrada e : entradas) {
            boolean temResp = e.contaId() != null && !e.contaId().isBlank();
            SquadMember m = temResp ? porConta.get(e.contaId().toLowerCase(Locale.ROOT)) : null;
            String nome = !temResp ? SEM_RESPONSAVEL : m != null && m.getDisplayName() != null ? m.getDisplayName()
                    : e.contaNome() != null && !e.contaNome().isBlank() ? e.contaNome() : "Pessoa fora do time";
            String papel = !temResp ? SEM_RESPONSAVEL : m != null ? RoleNames.canonical(m.getRole()) : "Fora do time";
            String conta = temResp ? e.contaId().toLowerCase(Locale.ROOT) : SEM_RESPONSAVEL;
            Double horas = e.estimativaSec() == null ? null : Math.round(e.estimativaSec() / 360.0) / 10.0;
            double[] a = acc.computeIfAbsent(papel, k -> new LinkedHashMap<>()).computeIfAbsent(conta, k -> new double[5]);
            nomeDe.putIfAbsent(conta, nome);
            a[1]++;
            if (horas == null) {
                a[2]++;
                semEst++;
            } else {
                a[0] += horas;
                total += horas;
            }
            if (!temResp) semResp++;
            itens.add(new Item(e.chave(), e.titulo(), e.tipo(), e.status(), e.concluido(), temResp ? nome : null, papel, horas));
        }
        List<Papel> papeis = new ArrayList<>();
        for (Map.Entry<String, Map<String, double[]>> p : acc.entrySet()) {
            List<Pessoa> detalhe = new ArrayList<>();
            double h = 0, c = 0;
            boolean temCap = false;
            int n = 0, se = 0;
            for (Map.Entry<String, double[]> pe : p.getValue().entrySet()) {
                double[] a = pe.getValue();
                boolean tem = a[4] == 1 && a[3] > 0;
                Double carga = tem ? round1(a[0] * 100 / a[3]) : null;
                detalhe.add(new Pessoa(nomeDe.get(pe.getKey()), round1(a[0]), (int) a[1], a[4] == 1 ? round1(a[3]) : null, carga, carga == null ? null : sinal(carga), a[4] == 1 ? cap.detalhes().get(pe.getKey()) : null));
                h += a[0];
                n += (int) a[1];
                se += (int) a[2];
                if (a[4] == 1) {
                    c += a[3];
                    temCap = true;
                }
            }
            detalhe.sort(Comparator.comparingDouble(Pessoa::horas).reversed().thenComparing(Pessoa::nome));
            papeis.add(new Papel(p.getKey(), SEM_RESPONSAVEL.equals(p.getKey()) ? 0 : detalhe.size(), round1(h), n, se,
                    temCap ? round1(c) : null, temCap && c > 0 ? round1(h * 100 / c) : null, detalhe));
        }
        papeis.sort(Comparator.comparing((Papel p) -> SEM_RESPONSAVEL.equals(p.papel()) || "Fora do time".equals(p.papel()))
                .thenComparing(Comparator.comparingDouble(Papel::horas).reversed()));
        double capTotal = cap.porConta().values().stream().mapToDouble(Double::doubleValue).sum();
        return new Resultado(true, sprint, round1(total), entradas.size(), semEst, semResp,
                cap.porConta().isEmpty() ? null : round1(capTotal), capTotal > 0 ? round1(total * 100 / capTotal) : null, cap.diasUteis(),
                papeis, itens, truncado);
    }

    private static double round1(double v) {
        return Math.round(v * 10.0) / 10.0;
    }
}

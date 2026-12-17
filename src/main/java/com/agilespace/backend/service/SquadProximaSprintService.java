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
 * parte, nunca como zero escondido.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class SquadProximaSprintService {

    private static final int PAGE = 100;
    private static final int MAX_PAGES = 5;
    private static final List<String> FIELDS = List.of("summary", "issuetype", "status", "assignee", "timeoriginalestimate");
    static final String SEM_RESPONSAVEL = "Sem responsável";

    private final SprintPlanJiraService nextSprintService;
    private final JiraService jiraService;
    private final SquadService squadService;
    private final SquadMemberRepository memberRepository;
    private final UserJiraConfigRepository userJiraConfigRepository;
    private final ObjectMapper objectMapper;

    // ---------------------------------------------------------------- resposta

    public record Sprint(String id, String nome, String inicio, String fim, String objetivo) {}

    public record Pessoa(String nome, double horas, int itens) {}

    public record Papel(String papel, int pessoas, double horas, int itens, int semEstimativa, List<Pessoa> detalhe) {}

    public record Item(String chave, String titulo, String tipo, String status, boolean concluido, String responsavel,
                       String papel, Double horas) {}

    public record Resultado(boolean encontrada, Sprint sprint, double horasTotais, int itensTotais, int itensSemEstimativa,
                            int itensSemResponsavel, List<Papel> papeis, List<Item> itens, boolean truncado) {}

    /** Issue como veio do Jira, já reduzida ao que a conta usa. */
    record Entrada(String chave, String titulo, String tipo, String status, boolean concluido, String contaId, String contaNome,
                   Long estimativaSec) {}

    // ----------------------------------------------------------------- carregar

    public Resultado carregar(String squadId, String userId) {
        NextSprintView next = nextSprintService.nextSprint(squadId, userId);
        if (!next.found()) return new Resultado(false, null, 0, 0, 0, 0, List.of(), List.of(), false);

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
        return calcular(sprint, entradas, memberRepository.findBySquadIdOrderByDisplayNameAsc(squadId), truncado);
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

    static Resultado calcular(Sprint sprint, List<Entrada> entradas, List<SquadMember> roster, boolean truncado) {
        Map<String, SquadMember> porConta = new LinkedHashMap<>();
        for (SquadMember m : roster) {
            if (m.getJiraAccountId() != null && !m.getJiraAccountId().isBlank()) porConta.put(m.getJiraAccountId().toLowerCase(Locale.ROOT), m);
        }
        Map<String, Map<String, double[]>> acc = new LinkedHashMap<>();   // papel -> pessoa -> [horas, itens, semEstimativa]
        List<Item> itens = new ArrayList<>();
        double total = 0;
        int semEst = 0, semResp = 0;
        for (Entrada e : entradas) {
            boolean temResp = e.contaId() != null && !e.contaId().isBlank();
            SquadMember m = temResp ? porConta.get(e.contaId().toLowerCase(Locale.ROOT)) : null;
            String nome = !temResp ? SEM_RESPONSAVEL : m != null && m.getDisplayName() != null ? m.getDisplayName()
                    : e.contaNome() != null && !e.contaNome().isBlank() ? e.contaNome() : "Pessoa fora do time";
            String papel = !temResp ? SEM_RESPONSAVEL : m != null ? RoleNames.canonical(m.getRole()) : "Fora do time";
            Double horas = e.estimativaSec() == null ? null : Math.round(e.estimativaSec() / 360.0) / 10.0;
            double[] a = acc.computeIfAbsent(papel, k -> new LinkedHashMap<>()).computeIfAbsent(nome, k -> new double[3]);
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
            double h = 0;
            int n = 0, se = 0;
            for (Map.Entry<String, double[]> pe : p.getValue().entrySet()) {
                double[] a = pe.getValue();
                detalhe.add(new Pessoa(pe.getKey(), round1(a[0]), (int) a[1]));
                h += a[0];
                n += (int) a[1];
                se += (int) a[2];
            }
            detalhe.sort(Comparator.comparingDouble(Pessoa::horas).reversed().thenComparing(Pessoa::nome));
            papeis.add(new Papel(p.getKey(), SEM_RESPONSAVEL.equals(p.getKey()) ? 0 : detalhe.size(), round1(h), n, se, detalhe));
        }
        papeis.sort(Comparator.comparing((Papel p) -> SEM_RESPONSAVEL.equals(p.papel()) || "Fora do time".equals(p.papel()))
                .thenComparing(Comparator.comparingDouble(Papel::horas).reversed()));
        return new Resultado(true, sprint, round1(total), entradas.size(), semEst, semResp, papeis, itens, truncado);
    }

    private static double round1(double v) {
        return Math.round(v * 10.0) / 10.0;
    }
}

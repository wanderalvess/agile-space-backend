package com.agilespace.backend.service;

import com.agilespace.backend.domain.MeuTrabalhoNota;
import com.agilespace.backend.domain.SquadMember;
import com.agilespace.backend.domain.User;
import com.agilespace.backend.domain.UserJiraConfig;
import com.agilespace.backend.dto.JiraSearchRequest;
import com.agilespace.backend.repository.MeuTrabalhoNotaRepository;
import com.agilespace.backend.repository.SquadMemberRepository;
import com.agilespace.backend.repository.UserJiraConfigRepository;
import com.agilespace.backend.repository.UserRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * "Meu trabalho no Jira": as issues em que a própria pessoa lançou horas num período, lidas do Jira na hora com o token
 * dela (o período pode ir além da janela de 10 dias úteis que o Acompanhamento guarda), mais a stack e a observação que
 * ela escreveu em cada uma. Só mostra horas dela: lançamentos de colegas na mesma issue nunca entram na soma.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class MeuTrabalhoService {

    public static final List<String> STACKS = List.of("Java", "Banco", "Delphi");
    static final int MAX_DIAS = 366;
    static final int PAGE = 50;
    static final int MAX_PAGES = 10;
    static final int MAX_OBS = 500;
    static final Pattern KEY = Pattern.compile("[A-Za-z][A-Za-z0-9_]{0,19}-\\d{1,9}");
    static final ZoneId ZONE = ZoneId.of("America/Sao_Paulo");
    static final String MSG_SEM_CONTA = "Cadastre a sua conta do Jira em Configurações para ver o seu trabalho.";

    private final JiraService jiraService;
    private final UserRepository userRepository;
    private final UserJiraConfigRepository userJiraConfigRepository;
    private final SquadMemberRepository memberRepository;
    private final MeuTrabalhoNotaRepository notaRepository;
    private final ObjectMapper objectMapper;

    public record Item(String chave, String titulo, String tipo, double horas, String ultimoDia, String stack, String observacao) {}

    public record Resultado(String de, String ate, double horasTotais, boolean truncado, String jiraUrl, List<Item> itens) {}

    public record NotaRequest(String stack, String observacao) {}

    public record Nota(String chave, String stack, String observacao) {}

    /** Uma issue com as horas da pessoa no período, antes de juntar com as anotações. */
    record Trabalho(String chave, String titulo, String tipo, long segundos, LocalDate ultimoDia) {}

    // ---------------------------------------------------------------- leitura

    public Resultado listar(String userId, LocalDate de, LocalDate ate) {
        if (de == null || ate == null || ate.isBefore(de)) throw bad("Período inválido: a data final não pode ser antes da inicial.");
        if (de.plusDays(MAX_DIAS).isBefore(ate)) throw bad("Escolha um período de até um ano.");
        Set<String> minhas = minhasContas(userId);
        if (minhas.isEmpty()) throw new ResponseStatusException(HttpStatus.CONFLICT, MSG_SEM_CONTA);
        UserJiraConfig cfg = userJiraConfigRepository.findById(userId).orElseThrow(
                () -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "Configure seu Token de Acesso do Jira em Conexão Jira."));
        if (cfg.getDomain() == null || cfg.getDomain().isBlank()) throw bad("Configure seu Token de Acesso do Jira em Conexão Jira.");

        // worklogDate usa o fuso de quem consulta: alarga um dia para cada lado e filtra pelo "started" de cada lançamento.
        String jql = "worklogAuthor = currentUser() AND worklogDate >= \"" + de.minusDays(1) + "\" AND worklogDate <= \"" + ate.plusDays(1) + "\"";
        Map<String, Trabalho> acc = new LinkedHashMap<>();
        boolean truncado = false;
        for (int page = 0; page < MAX_PAGES; page++) {
            JiraSearchRequest req = new JiraSearchRequest();
            req.setDomain(cfg.getDomain());
            req.setToken(cfg.getToken());
            req.setJql(jql);
            req.setFields(List.of("summary", "issuetype", "worklog"));
            req.setMaxResults(PAGE);
            req.setStartAt(page * PAGE);
            JsonNode root = buscar(req);
            for (JsonNode issue : root.path("issues")) {
                String key = issue.path("key").asText("");
                if (key.isBlank()) continue;
                JsonNode wl = issue.path("fields").path("worklog");
                JsonNode logs = wl.path("worklogs");
                List<JsonNode> todos = new ArrayList<>();
                // A busca devolve só os primeiros 20 lançamentos da issue: se há mais, lê todos (senão subconta).
                if (wl.path("total").asInt(logs.size()) > logs.size()) todos.addAll(jiraService.listWorklogs(cfg.getDomain(), cfg.getToken(), key));
                else logs.forEach(todos::add);
                acumular(acc, key, issue.path("fields").path("summary").asText(""), issue.path("fields").path("issuetype").path("name").asText(""),
                        todos, minhas, de, ate);
            }
            if ((page + 1) * PAGE >= root.path("total").asInt(0)) break;
            if (page == MAX_PAGES - 1) truncado = true;
        }
        return montar(de, ate, new ArrayList<>(acc.values()), anotacoes(userId, acc.keySet()), truncado, urlBase(cfg.getDomain()));
    }

    /** Soma os lançamentos da própria pessoa dentro do período; ignora os de outros autores e os fora das datas. */
    static void acumular(Map<String, Trabalho> acc, String chave, String titulo, String tipo, List<JsonNode> logs,
                         Set<String> minhas, LocalDate de, LocalDate ate) {
        long seg = 0;
        LocalDate ultimo = null;
        for (JsonNode wl : logs) {
            if (!ehMeu(wl.path("author"), minhas)) continue;
            LocalDate dia = SquadHoursService.startedDay(wl.path("started").asText(""), ZONE);
            if (dia == null || dia.isBefore(de) || dia.isAfter(ate)) continue;
            seg += Math.max(0, wl.path("timeSpentSeconds").asLong(0));
            if (ultimo == null || dia.isAfter(ultimo)) ultimo = dia;
        }
        if (ultimo != null) acc.put(chave, new Trabalho(chave, titulo, tipo, seg, ultimo));
    }

    static boolean ehMeu(JsonNode autor, Set<String> minhas) {
        for (String f : new String[] {"accountId", "name", "key", "emailAddress"}) {
            String v = autor.path(f).asText("").trim().toLowerCase(Locale.ROOT);
            if (!v.isEmpty() && minhas.contains(v)) return true;
        }
        return false;
    }

    /** Endereço do Jira para abrir a issue; só http(s), nunca outro esquema. */
    static String urlBase(String domain) {
        String d = domain == null ? "" : domain.trim();
        if (d.isEmpty()) return "";
        String url = d.matches("(?i)^https?://.*") ? d : "https://" + d;
        return url.matches("(?i)^https?://[A-Za-z0-9.:_-]+(/[A-Za-z0-9._~/-]*)?$") ? url.replaceAll("/+$", "") : "";
    }

    static Resultado montar(LocalDate de, LocalDate ate, List<Trabalho> trabalhos, Map<String, MeuTrabalhoNota> notas, boolean truncado, String jiraUrl) {
        List<Item> itens = new ArrayList<>();
        double total = 0;
        for (Trabalho t : trabalhos) {
            MeuTrabalhoNota n = notas.get(t.chave());
            double h = Math.round(t.segundos() / 360.0) / 10.0;
            total += t.segundos();
            itens.add(new Item(t.chave(), t.titulo(), t.tipo().isBlank() ? "Sem tipo" : t.tipo(), h, t.ultimoDia().toString(),
                    n == null || n.getStack() == null ? "" : n.getStack(), n == null || n.getObservacao() == null ? "" : n.getObservacao()));
        }
        itens.sort(Comparator.comparing(Item::ultimoDia).reversed().thenComparing(Item::chave));
        return new Resultado(de.toString(), ate.toString(), Math.round(total / 360.0) / 10.0, truncado, jiraUrl, itens);
    }

    // ---------------------------------------------------------------- anotações

    public Nota salvarNota(String userId, String chave, NotaRequest req) {
        if (chave == null || !KEY.matcher(chave).matches()) throw bad("Número de issue inválido.");
        String key = chave.toUpperCase(Locale.ROOT);
        String stack = req == null || req.stack() == null ? "" : req.stack().trim();
        if (!stack.isEmpty() && !STACKS.contains(stack)) throw bad("Stack inválida: use Java, Banco ou Delphi.");
        String obs = req == null || req.observacao() == null ? "" : req.observacao().strip();
        if (obs.length() > MAX_OBS) throw bad("A observação pode ter até " + MAX_OBS + " caracteres.");
        MeuTrabalhoNota n = notaRepository.findByUserIdAndIssueKey(userId, key)
                .orElseGet(() -> MeuTrabalhoNota.builder().userId(userId).issueKey(key).build());
        n.setStack(stack.isEmpty() ? null : stack);
        n.setObservacao(obs.isEmpty() ? null : obs);
        n.setAtualizadoEm(LocalDateTime.now(ZONE));
        notaRepository.save(n);
        return new Nota(key, stack, obs);
    }

    private Map<String, MeuTrabalhoNota> anotacoes(String userId, Set<String> chaves) {
        Map<String, MeuTrabalhoNota> out = new LinkedHashMap<>();
        if (chaves.isEmpty()) return out;
        for (MeuTrabalhoNota n : notaRepository.findByUserIdAndIssueKeyIn(userId, chaves)) out.put(n.getIssueKey(), n);
        return out;
    }

    // ---------------------------------------------------------------- apoio

    /** As identificações da pessoa no Jira (conta, usuário ou chave), em minúsculas: a do cadastro e as dos vínculos com squads. */
    private Set<String> minhasContas(String userId) {
        Set<String> ids = new HashSet<>();
        userRepository.findById(userId).map(User::getJiraAccountId).filter(j -> !j.isBlank()).ifPresent(j -> ids.add(j.trim().toLowerCase(Locale.ROOT)));
        for (SquadMember m : memberRepository.findByClaimedByUid(userId)) {
            if (m.getJiraAccountId() != null && !m.getJiraAccountId().isBlank()) ids.add(m.getJiraAccountId().trim().toLowerCase(Locale.ROOT));
        }
        return ids;
    }

    private JsonNode buscar(JiraSearchRequest req) {
        ResponseEntity<String> resp;
        try {
            resp = jiraService.searchIssues(req);
        } catch (RuntimeException e) {
            log.warn("[meu-trabalho] falha ao consultar o Jira: {}", e.getClass().getSimpleName());
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Não foi possível consultar o Jira agora. Tente de novo.");
        }
        if (resp == null || !resp.getStatusCode().is2xxSuccessful() || resp.getBody() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "O Jira não respondeu com o seu trabalho.");
        }
        try {
            return objectMapper.readTree(resp.getBody());
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Resposta inesperada do Jira.");
        }
    }

    private static ResponseStatusException bad(String msg) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, msg);
    }
}

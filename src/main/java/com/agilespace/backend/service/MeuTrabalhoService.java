package com.agilespace.backend.service;

import com.agilespace.backend.domain.MeuTrabalhoManual;
import com.agilespace.backend.domain.MeuTrabalhoNota;
import com.agilespace.backend.domain.SquadMember;
import com.agilespace.backend.domain.User;
import com.agilespace.backend.domain.UserJiraConfig;
import com.agilespace.backend.dto.JiraSearchRequest;
import com.agilespace.backend.repository.MeuTrabalhoManualRepository;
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

import java.math.BigDecimal;
import java.math.RoundingMode;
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
import java.util.TreeMap;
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

    public static final List<String> STACKS = List.of("Java", "Banco", "Delphi", "WSH", "Gestão");
    static final String MSG_STACK = "Stack inválida: use Java, Banco, Delphi, WSH ou Gestão.";
    static final String TIPO_MANUAL = "Fora do Jira";
    static final int MAX_TITULO = 200;
    static final double MAX_HORAS = 999;
    static final int MAX_DIAS = 366;
    static final int PAGE = 50;
    static final int MAX_PAGES = 10;
    static final int MAX_OBS = 500;
    static final Pattern KEY = Pattern.compile("[A-Za-z][A-Za-z0-9_]{0,19}-\\d{1,9}");
    static final ZoneId ZONE = ZoneId.of("America/Sao_Paulo");
    static final String MSG_SEM_CONTA = "Conecte o seu Jira em Meu perfil › Jira para ver o seu trabalho.";

    private final JiraService jiraService;
    private final UserRepository userRepository;
    private final UserJiraConfigRepository userJiraConfigRepository;
    private final SquadMemberRepository memberRepository;
    private final MeuTrabalhoNotaRepository notaRepository;
    private final MeuTrabalhoManualRepository manualRepository;
    private final ObjectMapper objectMapper;

    /**
     * {@code manual} = tarefa feita fora do Jira (chave MEU-n), com horas e data escritas pela própria pessoa.
     * {@code principal}/{@code principalTitulo}: a issue mãe, quando é subtarefa (as horas vão na sub, a planilha e a
     * conversa usam a principal). {@code herdadaDe}: a stack ou a observação veio da anotação da principal, porque a
     * subtarefa não tem a sua; nulo quando tudo é da própria linha. {@code dias}: horas em cada dia (aaaa-mm-dd), para o
     * gráfico e a visão por dia.
     */
    public record Item(String chave, String titulo, String tipo, double horas, String ultimoDia, String stack, String observacao, boolean manual,
                       String principal, String principalTitulo, String herdadaDe, Map<String, Double> dias) {
        public Item(String chave, String titulo, String tipo, double horas, String ultimoDia, String stack, String observacao, boolean manual,
                    String principal, String principalTitulo, String herdadaDe) {
            this(chave, titulo, tipo, horas, ultimoDia, stack, observacao, manual, principal, principalTitulo, herdadaDe, Map.of());
        }

        public Item(String chave, String titulo, String tipo, double horas, String ultimoDia, String stack, String observacao, boolean manual) {
            this(chave, titulo, tipo, horas, ultimoDia, stack, observacao, manual, null, null, null);
        }

        public Item(String chave, String titulo, String tipo, double horas, String ultimoDia, String stack, String observacao) {
            this(chave, titulo, tipo, horas, ultimoDia, stack, observacao, false);
        }
    }

    /** Uma tarefa fora do Jira, criada ou alterada pela pessoa. */
    public record ManualRequest(String titulo, String data, Double horas, String stack, String observacao) {}

    public record Resultado(String de, String ate, double horasTotais, boolean truncado, String jiraUrl, List<Item> itens) {}

    public record NotaRequest(String stack, String observacao) {}

    public record Nota(String chave, String stack, String observacao) {}

    /** Uma issue com as horas da pessoa no período, antes de juntar com as anotações. */
    record Trabalho(String chave, String titulo, String tipo, long segundos, LocalDate ultimoDia, String principal, String principalTitulo, Map<LocalDate, Long> porDia) {
        Trabalho(String chave, String titulo, String tipo, long segundos, LocalDate ultimoDia) {
            this(chave, titulo, tipo, segundos, ultimoDia, null, null, Map.of(ultimoDia, segundos));
        }

        Trabalho comPrincipal(String chave, String titulo) {
            return chave == null || chave.isBlank() ? this : new Trabalho(this.chave, this.titulo, tipo, segundos, ultimoDia, chave, titulo, porDia);
        }
    }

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
            req.setFields(List.of("summary", "issuetype", "worklog", "parent"));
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
                JsonNode pai = issue.path("fields").path("parent");
                acc.computeIfPresent(key, (k, t) -> t.comPrincipal(pai.path("key").asText(""), pai.path("fields").path("summary").asText("")));
            }
            if ((page + 1) * PAGE >= root.path("total").asInt(0)) break;
            if (page == MAX_PAGES - 1) truncado = true;
        }
        // As anotações das principais entram também: a planilha (e a conversa) usam a principal; as horas, a subtarefa.
        Set<String> chaves = new HashSet<>(acc.keySet());
        for (Trabalho t : acc.values()) if (t.principal() != null) chaves.add(t.principal());
        Resultado jira = montar(de, ate, new ArrayList<>(acc.values()), anotacoes(userId, chaves), truncado, urlBase(cfg.getDomain()));
        return comManuais(jira, manualRepository.findByUserIdAndDataBetween(userId, de, ate));
    }

    /** Junta as tarefas fora do Jira do período à lista (e ao total), na mesma ordem: a mais recente primeiro. */
    static Resultado comManuais(Resultado r, List<MeuTrabalhoManual> manuais) {
        if (manuais == null || manuais.isEmpty()) return r;
        List<Item> itens = new ArrayList<>(r.itens());
        double total = r.horasTotais();
        for (MeuTrabalhoManual m : manuais) {
            Item it = item(m);
            itens.add(it);
            total += it.horas();
        }
        itens.sort(Comparator.comparing(Item::ultimoDia).reversed().thenComparing(Item::chave));
        return new Resultado(r.de(), r.ate(), Math.round(total * 10) / 10.0, r.truncado(), r.jiraUrl(), itens);
    }

    static Item item(MeuTrabalhoManual m) {
        return new Item(m.chave(), m.getTitulo(), TIPO_MANUAL, m.getHoras() == null ? 0 : m.getHoras().doubleValue(), m.getData().toString(),
                m.getStack() == null ? "" : m.getStack(), m.getObservacao() == null ? "" : m.getObservacao(), true,
                null, null, null, Map.of(m.getData().toString(), m.getHoras() == null ? 0 : m.getHoras().doubleValue()));
    }

    /** Soma os lançamentos da própria pessoa dentro do período; ignora os de outros autores e os fora das datas. */
    static void acumular(Map<String, Trabalho> acc, String chave, String titulo, String tipo, List<JsonNode> logs,
                         Set<String> minhas, LocalDate de, LocalDate ate) {
        long seg = 0;
        LocalDate ultimo = null;
        Map<LocalDate, Long> porDia = new TreeMap<>();
        for (JsonNode wl : logs) {
            if (!ehMeu(wl.path("author"), minhas)) continue;
            LocalDate dia = SquadHoursService.startedDay(wl.path("started").asText(""), ZONE);
            if (dia == null || dia.isBefore(de) || dia.isAfter(ate)) continue;
            long s = Math.max(0, wl.path("timeSpentSeconds").asLong(0));
            seg += s;
            porDia.merge(dia, s, Long::sum);
            if (ultimo == null || dia.isAfter(ultimo)) ultimo = dia;
        }
        if (ultimo != null) acc.put(chave, new Trabalho(chave, titulo, tipo, seg, ultimo, null, null, porDia));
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
            MeuTrabalhoNota p = t.principal() == null ? null : notas.get(t.principal());
            double h = Math.round(t.segundos() / 360.0) / 10.0;
            total += t.segundos();
            // Campo a campo: o que a subtarefa tem é dela; o que falta vem da principal (e a linha diz de onde veio).
            String stack = texto(n == null ? null : n.getStack());
            String obs = texto(n == null ? null : n.getObservacao());
            boolean herdou = false;
            if (stack.isEmpty() && p != null && !texto(p.getStack()).isEmpty()) { stack = texto(p.getStack()); herdou = true; }
            if (obs.isEmpty() && p != null && !texto(p.getObservacao()).isEmpty()) { obs = texto(p.getObservacao()); herdou = true; }
            Map<String, Double> dias = new LinkedHashMap<>();
            t.porDia().forEach((d, s) -> dias.put(d.toString(), Math.round(s / 36.0) / 100.0));
            itens.add(new Item(t.chave(), t.titulo(), t.tipo().isBlank() ? "Sem tipo" : t.tipo(), h, t.ultimoDia().toString(), stack, obs, false,
                    t.principal(), t.principal() == null ? null : t.principalTitulo(), herdou ? t.principal() : null, dias));
        }
        itens.sort(Comparator.comparing(Item::ultimoDia).reversed().thenComparing(Item::chave));
        return new Resultado(de.toString(), ate.toString(), Math.round(total / 360.0) / 10.0, truncado, jiraUrl, itens);
    }

    private static String texto(String s) {
        return s == null ? "" : s;
    }

    // ---------------------------------------------------------------- anotações

    public Nota salvarNota(String userId, String chave, NotaRequest req) {
        if (chave == null || !KEY.matcher(chave).matches()) throw bad("Número de issue inválido.");
        String key = chave.toUpperCase(Locale.ROOT);
        String stack = req == null || req.stack() == null ? "" : req.stack().trim();
        if (!stack.isEmpty() && !STACKS.contains(stack)) throw bad(MSG_STACK);
        if (key.startsWith(MeuTrabalhoManual.PREFIXO)) throw bad("Esta tarefa é fora do Jira: altere pela própria linha.");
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

    // ---------------------------------------------------------------- fora do Jira

    public Item criarManual(String userId, ManualRequest req) {
        MeuTrabalhoManual m = MeuTrabalhoManual.builder().userId(userId).criadoEm(LocalDateTime.now(ZONE)).build();
        aplicarManual(m, req);
        m.setNumero(manualRepository.maxNumero(userId) + 1);
        return item(manualRepository.save(m));
    }

    public Item alterarManual(String userId, String chave, ManualRequest req) {
        MeuTrabalhoManual m = manualDaPessoa(userId, chave);
        aplicarManual(m, req);
        return item(manualRepository.save(m));
    }

    public void excluirManual(String userId, String chave) {
        manualRepository.delete(manualDaPessoa(userId, chave));
    }

    private MeuTrabalhoManual manualDaPessoa(String userId, String chave) {
        Integer numero = numeroManual(chave);
        if (numero == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Tarefa não encontrada.");
        return manualRepository.findByUserIdAndNumero(userId, numero)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Tarefa não encontrada."));
    }

    /** "MEU-12" (ou "meu-12") vira 12; o resto, nulo. */
    static Integer numeroManual(String chave) {
        if (chave == null) return null;
        String c = chave.trim().toUpperCase(Locale.ROOT);
        if (!c.matches("MEU-\\d{1,9}")) return null;
        try { return Integer.valueOf(c.substring(4)); } catch (NumberFormatException e) { return null; }
    }

    static void aplicarManual(MeuTrabalhoManual m, ManualRequest req) {
        if (req == null) throw bad("Preencha a tarefa.");
        String titulo = req.titulo() == null ? "" : req.titulo().strip();
        if (titulo.isEmpty()) throw bad("Escreva o que foi feito.");
        if (titulo.length() > MAX_TITULO) throw bad("O nome pode ter até " + MAX_TITULO + " caracteres.");
        LocalDate data;
        try {
            data = LocalDate.parse(req.data() == null ? "" : req.data().trim());
        } catch (Exception e) {
            throw bad("Escolha a data em que o trabalho foi feito.");
        }
        double horas = req.horas() == null ? 0 : req.horas();
        if (Double.isNaN(horas) || horas < 0 || horas > MAX_HORAS) throw bad("Horas inválidas.");
        String stack = req.stack() == null ? "" : req.stack().trim();
        if (!stack.isEmpty() && !STACKS.contains(stack)) throw bad(MSG_STACK);
        String obs = req.observacao() == null ? "" : req.observacao().strip();
        if (obs.length() > MAX_OBS) throw bad("A observação pode ter até " + MAX_OBS + " caracteres.");
        m.setTitulo(titulo);
        m.setData(data);
        m.setHoras(BigDecimal.valueOf(horas).setScale(1, RoundingMode.HALF_UP));
        m.setStack(stack.isEmpty() ? null : stack);
        m.setObservacao(obs.isEmpty() ? null : obs);
        m.setAtualizadoEm(LocalDateTime.now(ZONE));
    }

    private Map<String, MeuTrabalhoNota> anotacoes(String userId, Set<String> chaves) {
        Map<String, MeuTrabalhoNota> out = new LinkedHashMap<>();
        if (chaves.isEmpty()) return out;
        for (MeuTrabalhoNota n : notaRepository.findByUserIdAndIssueKeyIn(userId, chaves)) out.put(n.getIssueKey(), n);
        return out;
    }

    // ---------------------------------------------------------------- apoio

    /** As identificações da pessoa no Jira (conta, usuário ou chave), em minúsculas: a do cadastro e as dos vínculos com squads. */
    Set<String> minhasContas(String userId) {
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

    static ResponseStatusException bad(String msg) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, msg);
    }
}

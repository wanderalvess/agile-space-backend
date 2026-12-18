package com.agilespace.backend.service;

import com.agilespace.backend.domain.MeuTrabalhoManual;
import com.agilespace.backend.domain.MeuTrabalhoNota;
import com.agilespace.backend.domain.UserJiraConfig;
import com.agilespace.backend.dto.JiraSearchRequest;
import com.agilespace.backend.repository.MeuTrabalhoManualRepository;
import com.agilespace.backend.repository.MeuTrabalhoNotaRepository;
import com.agilespace.backend.repository.UserJiraConfigRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.text.Normalizer;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Importa as observações (e a stack) de uma planilha de controle da pessoa para o "Meu trabalho". Não substitui o Jira:
 * só confere se cada número de issue da planilha existe e guarda a anotação nela. Duas etapas: {@link #conferir}
 * lê o arquivo e diz o que achou e o que não achou (nada é gravado); {@link #aplicar} grava o que a pessoa confirmou,
 * inclusive as linhas que ela vinculou a outra issue ou transformou em trabalho fora do Jira.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class MeuTrabalhoImportService {

    static final long MAX_BYTES = 5L * 1024 * 1024;
    static final int LOTE = 40;
    static final int MAX_ITENS = 3000;
    static final Pattern CHAVE = Pattern.compile("(?i)\\b([A-Z][A-Z0-9_]{0,19})-(\\d{1,9})\\b");
    static final Pattern TOKEN = Pattern.compile("(?i)([A-Z][A-Z0-9_]{0,19}-)?(\\d{1,9})");
    static final Pattern SEPARADOR = Pattern.compile("(?i)\\s*([/,;&+]|\\be\\b)?\\s*");
    static final String[] MESES = {"janeiro", "fevereiro", "marco", "abril", "maio", "junho", "julho", "agosto", "setembro", "outubro", "novembro", "dezembro"};

    private final JiraService jiraService;
    private final UserJiraConfigRepository userJiraConfigRepository;
    private final MeuTrabalhoNotaRepository notaRepository;
    private final MeuTrabalhoManualRepository manualRepository;
    private final ObjectMapper objectMapper;

    // ---------------------------------------------------------------- tipos

    /** Os nomes das colunas usadas (como estão no cabeçalho), ou vazio quando a coluna não foi achada. */
    public record Colunas(String chave, String observacao, String stack, String ano, String mes) {}

    /** Uma issue achada no Jira, com o que a planilha traz e o que já está salvo no portal. */
    public record Achada(String chave, String titulo, String tipo, String stack, String observacao,
                         String stackAtual, String observacaoAtual, List<Integer> linhas) {}

    /** Uma linha (ou um número dela) que não deu para ligar a uma issue. */
    public record NaoAchada(String id, int linha, String texto, String chave, String motivo, String stack, String observacao, String data) {}

    public record Conferencia(String arquivo, Colunas colunas, int linhasLidas, int linhasSemDados, List<Achada> achadas,
                              List<NaoAchada> naoAchadas, List<String> stacksNaoReconhecidas, boolean jiraIndisponivel) {}

    public record ItemAplicar(String chave, String stack, String observacao) {}

    public record ManualAplicar(String titulo, String data, String stack, String observacao) {}

    public record AplicarRequest(List<ItemAplicar> itens, List<ManualAplicar> manuais, boolean substituir) {}

    public record Aplicado(int notasNovas, int notasAtualizadas, int mantidas, int manuaisCriados) {}

    public record IssueResumo(String chave, String titulo, String tipo) {}

    /** O que uma linha da planilha diz, antes de conferir no Jira. */
    record Linha(int numero, String texto, List<String> chaves, String stack, String stackOriginal, String observacao, String data) {}

    // ---------------------------------------------------------------- conferir

    public Conferencia conferir(String userId, String nomeArquivo, byte[] bytes) {
        if (bytes == null || bytes.length == 0) throw MeuTrabalhoService.bad("Escolha a planilha.");
        if (bytes.length > MAX_BYTES) throw MeuTrabalhoService.bad("A planilha pode ter até 5 MB.");
        UserJiraConfig cfg = jira(userId);
        List<List<String>> tabela;
        try {
            tabela = PlanilhaLeitor.ler(nomeArquivo, bytes);
        } catch (PlanilhaLeitor.PlanilhaInvalida e) {
            throw MeuTrabalhoService.bad(e.getMessage());
        }
        int cab = linhaDoCabecalho(tabela);
        if (cab < 0) throw MeuTrabalhoService.bad("Não achei a coluna com o número das issues (ex.: TAREFA, Issue ou Chave).");
        List<String> cabecalho = tabela.get(cab);
        int[] col = colunas(cabecalho, tabela.subList(cab + 1, tabela.size()));
        Colunas nomes = new Colunas(nome(cabecalho, col[0]), nome(cabecalho, col[1]), nome(cabecalho, col[2]), nome(cabecalho, col[3]), nome(cabecalho, col[4]));

        List<Linha> linhas = new ArrayList<>();
        Set<String> stacksNao = new LinkedHashSet<>();
        int semDados = 0;
        for (int i = cab + 1; i < tabela.size(); i++) {
            List<String> r = tabela.get(i);
            String texto = cel(r, col[0]);
            String obs = limitar(cel(r, col[1]));
            String stackOrig = cel(r, col[2]);
            String stack = stack(stackOrig);
            if (!stackOrig.isEmpty() && stack.isEmpty()) stacksNao.add(stackOrig);
            if (texto.isEmpty() && obs.isEmpty() && stackOrig.isEmpty()) continue; // linha em branco
            if (obs.isEmpty() && stack.isEmpty()) { semDados++; continue; }       // nada a importar
            linhas.add(new Linha(i + 1, texto, chaves(texto), stack, stackOrig, obs, data(cel(r, col[3]), cel(r, col[4]))));
        }

        Set<String> todas = new LinkedHashSet<>();
        linhas.forEach(l -> todas.addAll(l.chaves()));
        Map<String, IssueResumo> existe = new HashMap<>();
        boolean indisponivel = false;
        try {
            existe = existentes(cfg, new ArrayList<>(todas));
        } catch (ResponseStatusException e) {
            indisponivel = true;
        }

        Map<String, String[]> porChave = new LinkedHashMap<>(); // chave -> {stack, obs}
        Map<String, List<Integer>> linhasDaChave = new HashMap<>();
        List<NaoAchada> nao = new ArrayList<>();
        for (Linha l : linhas) {
            if (l.chaves().isEmpty()) {
                nao.add(new NaoAchada("L" + l.numero(), l.numero(), l.texto(), "", l.texto().isEmpty() ? "Linha sem número de issue" : "Não reconheci um número de issue",
                        l.stack(), l.observacao(), l.data()));
                continue;
            }
            for (String c : l.chaves()) {
                IssueResumo is = existe.get(c);
                if (is == null) {
                    nao.add(new NaoAchada("L" + l.numero() + ":" + c, l.numero(), l.texto(), c,
                            indisponivel ? "O Jira não respondeu: não deu para conferir" : "Não existe no Jira ou você não tem acesso",
                            l.stack(), l.observacao(), l.data()));
                    continue;
                }
                String[] v = porChave.computeIfAbsent(is.chave(), k -> new String[] {"", ""});
                if (v[0].isEmpty()) v[0] = l.stack();
                v[1] = juntar(v[1], l.observacao());
                linhasDaChave.computeIfAbsent(is.chave(), k -> new ArrayList<>()).add(l.numero());
            }
        }
        Map<String, MeuTrabalhoNota> atuais = new HashMap<>();
        if (!porChave.isEmpty()) {
            for (MeuTrabalhoNota n : notaRepository.findByUserIdAndIssueKeyIn(userId, porChave.keySet())) atuais.put(n.getIssueKey(), n);
        }
        Map<String, IssueResumo> porChaveReal = new HashMap<>();
        existe.values().forEach(is -> porChaveReal.put(is.chave(), is));
        List<Achada> achadas = new ArrayList<>();
        porChave.forEach((k, v) -> {
            IssueResumo is = porChaveReal.get(k);
            MeuTrabalhoNota n = atuais.get(k);
            achadas.add(new Achada(k, is == null ? "" : is.titulo(), is == null ? "" : is.tipo(), v[0], v[1],
                    n == null || n.getStack() == null ? "" : n.getStack(), n == null || n.getObservacao() == null ? "" : n.getObservacao(),
                    List.copyOf(linhasDaChave.getOrDefault(k, List.of()))));
        });
        return new Conferencia(nomeArquivo == null ? "" : nomeArquivo, nomes, linhas.size() + semDados, semDados, achadas, nao,
                List.copyOf(stacksNao), indisponivel);
    }

    /** Para o "vincular": a issue existe e a pessoa tem acesso? */
    public IssueResumo issue(String userId, String chave) {
        String c = chave == null ? "" : chave.trim().toUpperCase(Locale.ROOT);
        if (!MeuTrabalhoService.KEY.matcher(c).matches() || c.startsWith(MeuTrabalhoManual.PREFIXO)) throw MeuTrabalhoService.bad("Número de issue inválido.");
        IssueResumo is = existentes(jira(userId), List.of(c)).get(c);
        if (is == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Não achei " + c + " no Jira (ou você não tem acesso).");
        return is;
    }

    // ---------------------------------------------------------------- aplicar

    @Transactional
    public Aplicado aplicar(String userId, AplicarRequest req) {
        List<ItemAplicar> itens = req == null || req.itens() == null ? List.of() : req.itens();
        List<ManualAplicar> manuais = req == null || req.manuais() == null ? List.of() : req.manuais();
        if (itens.size() + manuais.size() > MAX_ITENS) throw MeuTrabalhoService.bad("Importe até " + MAX_ITENS + " tarefas de cada vez.");
        boolean substituir = req != null && req.substituir();

        // A mesma issue pode vir de várias linhas (ou de um vínculo): junta antes de gravar.
        Map<String, String[]> porChave = new LinkedHashMap<>();
        for (ItemAplicar it : itens) {
            if (it == null || it.chave() == null) continue;
            String k = it.chave().trim().toUpperCase(Locale.ROOT);
            if (!MeuTrabalhoService.KEY.matcher(k).matches() || k.startsWith(MeuTrabalhoManual.PREFIXO)) throw MeuTrabalhoService.bad("Número de issue inválido: " + k);
            String st = it.stack() == null ? "" : it.stack().trim();
            if (!st.isEmpty() && !MeuTrabalhoService.STACKS.contains(st)) throw MeuTrabalhoService.bad(MeuTrabalhoService.MSG_STACK);
            String[] v = porChave.computeIfAbsent(k, x -> new String[] {"", ""});
            if (v[0].isEmpty()) v[0] = st;
            v[1] = juntar(v[1], it.observacao() == null ? "" : limitar(it.observacao().strip()));
        }
        Map<String, MeuTrabalhoNota> atuais = new HashMap<>();
        if (!porChave.isEmpty()) {
            for (MeuTrabalhoNota n : notaRepository.findByUserIdAndIssueKeyIn(userId, porChave.keySet())) atuais.put(n.getIssueKey(), n);
        }
        LocalDateTime agora = LocalDateTime.now(MeuTrabalhoService.ZONE);
        int novas = 0, atualizadas = 0, mantidas = 0;
        List<MeuTrabalhoNota> salvar = new ArrayList<>();
        for (Map.Entry<String, String[]> e : porChave.entrySet()) {
            String st = e.getValue()[0], obs = e.getValue()[1];
            MeuTrabalhoNota n = atuais.get(e.getKey());
            if (n == null) {
                if (st.isEmpty() && obs.isEmpty()) continue;
                salvar.add(MeuTrabalhoNota.builder().userId(userId).issueKey(e.getKey())
                        .stack(st.isEmpty() ? null : st).observacao(obs.isEmpty() ? null : obs).atualizadoEm(agora).build());
                novas++;
                continue;
            }
            String stAtual = n.getStack() == null ? "" : n.getStack();
            String obsAtual = n.getObservacao() == null ? "" : n.getObservacao();
            String stNova = escolher(stAtual, st, substituir);
            String obsNova = escolher(obsAtual, obs, substituir);
            if (stNova.equals(stAtual) && obsNova.equals(obsAtual)) { mantidas++; continue; }
            n.setStack(stNova.isEmpty() ? null : stNova);
            n.setObservacao(obsNova.isEmpty() ? null : obsNova);
            n.setAtualizadoEm(agora);
            salvar.add(n);
            atualizadas++;
        }
        notaRepository.saveAll(salvar);

        int criados = 0;
        int numero = manuais.isEmpty() ? 0 : manualRepository.maxNumero(userId);
        List<MeuTrabalhoManual> novosManuais = new ArrayList<>();
        for (ManualAplicar m : manuais) {
            if (m == null) continue;
            String titulo = m.titulo() == null ? "" : m.titulo().strip();
            if (titulo.length() > MeuTrabalhoService.MAX_TITULO) titulo = titulo.substring(0, MeuTrabalhoService.MAX_TITULO - 1) + "…";
            MeuTrabalhoManual novo = MeuTrabalhoManual.builder().userId(userId).criadoEm(agora).build();
            MeuTrabalhoService.aplicarManual(novo, new MeuTrabalhoService.ManualRequest(titulo, m.data(), 0.0, m.stack(),
                    m.observacao() == null ? null : limitar(m.observacao().strip())));
            novo.setNumero(++numero);
            novosManuais.add(novo);
            criados++;
        }
        manualRepository.saveAll(novosManuais);
        return new Aplicado(novas, atualizadas, mantidas, criados);
    }

    /** O que fica salvo: o que a pessoa já escreveu vale, a não ser que ela peça para substituir (vazio nunca apaga). */
    static String escolher(String atual, String novo, boolean substituir) {
        if (novo == null || novo.isEmpty()) return atual;
        if (atual.isEmpty() || substituir) return novo;
        return atual;
    }

    // ---------------------------------------------------------------- planilha

    static int linhaDoCabecalho(List<List<String>> tabela) {
        int limite = Math.min(tabela.size(), 15);
        for (int i = 0; i < limite; i++) {
            for (String c : tabela.get(i)) if (ehColunaChave(plano(c))) return i;
        }
        // Sem cabeçalho reconhecível: a primeira linha com algum número de issue vira o começo dos dados.
        for (int i = 0; i < limite; i++) {
            for (String c : tabela.get(i)) {
                if (CHAVE.matcher(c).find()) return i == 0 ? -1 : i - 1;
            }
        }
        return -1;
    }

    static boolean ehColunaChave(String h) {
        return h.equals("tarefa") || h.equals("tarefas") || h.equals("issue") || h.equals("issues") || h.equals("chave") || h.equals("key")
                || h.equals("ticket") || h.equals("jira") || h.startsWith("numero da issue") || h.startsWith("n da issue") || h.equals("card");
    }

    /** {chave, observação, stack, ano, mês}: índice da coluna ou -1. */
    static int[] colunas(List<String> cab, List<List<String>> dados) {
        int[] c = {-1, -1, -1, -1, -1};
        for (int i = 0; i < cab.size(); i++) {
            String h = plano(cab.get(i));
            if (c[0] < 0 && ehColunaChave(h)) c[0] = i;
            else if (c[1] < 0 && (h.startsWith("observ") || h.equals("obs") || h.startsWith("obs.") || h.startsWith("nota") || h.startsWith("coment"))) c[1] = i;
            else if (c[2] < 0 && (h.equals("stack") || h.equals("tipo 2") || h.equals("tipo2") || h.startsWith("tecnologia") || h.startsWith("linguagem") || h.equals("frente"))) c[2] = i;
            else if (c[3] < 0 && h.equals("ano")) c[3] = i;
            else if (c[4] < 0 && (h.equals("mes") || h.equals("competencia"))) c[4] = i;
        }
        // Sem nome: a coluna em que a maior parte dos valores é um número de issue, um ano ou uma stack conhecida.
        if (c[0] < 0) c[0] = melhorColuna(cab.size(), dados, v -> CHAVE.matcher(v).find(), c);
        if (c[3] < 0) c[3] = melhorColuna(cab.size(), dados, v -> v.matches("20\\d\\d"), c);
        if (c[2] < 0) c[2] = melhorColuna(cab.size(), dados, v -> !stack(v).isEmpty(), c);
        if (c[4] < 0) c[4] = melhorColuna(cab.size(), dados, v -> mes(v) > 0, c);
        return c;
    }

    private static int melhorColuna(int largura, List<List<String>> dados, java.util.function.Predicate<String> teste, int[] usadas) {
        int melhor = -1, melhorN = 0;
        int amostra = Math.min(dados.size(), 200);
        for (int col = 0; col < Math.max(largura, 1) + 5; col++) {
            final int cc = col;
            if (java.util.Arrays.stream(usadas).anyMatch(u -> u == cc)) continue;
            int n = 0, preenchidas = 0;
            for (int i = 0; i < amostra; i++) {
                String v = cel(dados.get(i), col);
                if (v.isEmpty()) continue;
                preenchidas++;
                if (teste.test(v)) n++;
            }
            if (preenchidas > 0 && n * 2 > preenchidas && n > melhorN) { melhor = col; melhorN = n; }
        }
        return melhor;
    }

    /**
     * Os números de issue de uma célula, em maiúsculas e sem repetir. Entende "DDINTEGRA-12759 / 12761 / 12762"
     * (os números soltos herdam o projeto do anterior) e links do Jira (".../browse/DDPDV-1").
     */
    static List<String> chaves(String texto) {
        Set<String> out = new LinkedHashSet<>();
        if (texto == null || texto.isBlank()) return List.of();
        String prefixo = null;
        int fimAnterior = -1;
        Matcher m = TOKEN.matcher(texto);
        while (m.find()) {
            if (m.group(1) != null) {
                prefixo = m.group(1).toUpperCase(Locale.ROOT);
                out.add(prefixo + m.group(2));
                fimAnterior = m.end();
            } else if (prefixo != null && fimAnterior >= 0 && SEPARADOR.matcher(texto.substring(fimAnterior, m.start())).matches()) {
                // Número solto logo depois de uma issue, separado só por "/", ",", ";", "e": mesmo projeto.
                out.add(prefixo + m.group(2));
                fimAnterior = m.end();
            } else {
                fimAnterior = -1; // texto no meio (ex.: "encerrada 30/04"): números soltos depois disso não são issues
            }
        }
        return List.copyOf(out);
    }

    /** A stack do portal para o texto da planilha; vazio quando não reconhece. */
    static String stack(String v) {
        String s = plano(v);
        if (s.isEmpty()) return "";
        if (s.contains("java")) return "Java";
        if (s.contains("delphi")) return "Delphi";
        if (s.contains("wsh")) return "WSH";
        if (s.contains("gest")) return "Gestão";
        if (s.contains("pl/sql") || s.contains("plsql") || s.contains("sql") || s.contains("banco") || s.contains("oracle") || s.equals("bd") || s.contains("dba")) return "Banco";
        return "";
    }

    /** Primeiro dia do mês da linha (para criar trabalho fora do Jira); sem ano/mês, vazio. */
    static String data(String ano, String mes) {
        int a;
        try { a = Integer.parseInt(ano.trim()); } catch (NumberFormatException e) { return ""; }
        int m = mes(mes);
        if (a < 2000 || a > 2100 || m <= 0) return "";
        return LocalDate.of(a, m, 1).toString();
    }

    static int mes(String v) {
        String s = plano(v);
        if (s.isEmpty()) return 0;
        if (s.matches("\\d{1,2}")) { int n = Integer.parseInt(s); return n >= 1 && n <= 12 ? n : 0; }
        for (int i = 0; i < MESES.length; i++) if (s.equals(MESES[i]) || (s.length() >= 3 && MESES[i].startsWith(s))) return i + 1;
        return 0;
    }

    static String juntar(String a, String b) {
        if (b == null || b.isEmpty() || a.equals(b) || a.contains(b)) return a;
        if (a.isEmpty()) return b;
        return limitar(a + " · " + b);
    }

    static String limitar(String s) {
        String t = s == null ? "" : s.strip();
        return t.length() > MeuTrabalhoService.MAX_OBS ? t.substring(0, MeuTrabalhoService.MAX_OBS - 1) + "…" : t;
    }

    static String plano(String s) {
        if (s == null) return "";
        return Normalizer.normalize(s.trim().toLowerCase(Locale.ROOT), Normalizer.Form.NFD).replaceAll("\\p{M}", "").replaceAll("\\s+", " ");
    }

    private static String cel(List<String> r, int i) {
        return i < 0 || r == null || i >= r.size() || r.get(i) == null ? "" : r.get(i).trim();
    }

    private static String nome(List<String> cab, int i) {
        return i < 0 ? "" : (i < cab.size() && !cab.get(i).isBlank() ? cab.get(i).trim() : "Coluna " + (char) ('A' + Math.min(i, 25)));
    }

    // ---------------------------------------------------------------- Jira

    private UserJiraConfig jira(String userId) {
        UserJiraConfig cfg = userJiraConfigRepository.findById(userId).orElse(null);
        if (cfg == null || cfg.getDomain() == null || cfg.getDomain().isBlank()) throw MeuTrabalhoService.bad("Configure seu Token de Acesso do Jira em Conexão Jira.");
        return cfg;
    }

    /**
     * Quais das chaves existem (e a pessoa enxerga), em lotes. O Jira recusa a busca inteira quando uma chave não
     * existe: tira as chaves que ele citar no erro e tenta de novo. Chave pedida que volta com outro número (issue
     * movida de projeto) também conta como achada, pelo número novo.
     */
    Map<String, IssueResumo> existentes(UserJiraConfig cfg, List<String> chaves) {
        Map<String, IssueResumo> out = new HashMap<>();
        for (int i = 0; i < chaves.size(); i += LOTE) {
            List<String> lote = new ArrayList<>(chaves.subList(i, Math.min(chaves.size(), i + LOTE)));
            for (int tentativa = 0; tentativa < 8 && !lote.isEmpty(); tentativa++) {
                JiraSearchRequest req = new JiraSearchRequest();
                req.setDomain(cfg.getDomain());
                req.setToken(cfg.getToken());
                req.setJql("key in (" + String.join(",", lote) + ")");
                req.setFields(List.of("summary", "issuetype"));
                req.setMaxResults(100);
                req.setStartAt(0);
                ResponseEntity<String> resp;
                try {
                    resp = jiraService.searchIssues(req);
                } catch (RuntimeException e) {
                    throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Não foi possível consultar o Jira agora.");
                }
                JsonNode root = ler(resp == null ? null : resp.getBody());
                if (resp != null && resp.getStatusCode().is2xxSuccessful()) {
                    Set<String> devolvidas = new LinkedHashSet<>();
                    for (JsonNode is : root.path("issues")) {
                        String k = is.path("key").asText("").toUpperCase(Locale.ROOT);
                        if (k.isEmpty()) continue;
                        devolvidas.add(k);
                        out.put(k, new IssueResumo(k, is.path("fields").path("summary").asText(""), is.path("fields").path("issuetype").path("name").asText("")));
                    }
                    // Movida: o Jira devolve a chave nova. Liga a pedida que sobrou à devolvida que ninguém pediu (só se for uma para uma).
                    List<String> sobrou = lote.stream().filter(k -> !devolvidas.contains(k)).toList();
                    List<String> extras = devolvidas.stream().filter(k -> !lote.contains(k)).toList();
                    if (sobrou.size() == 1 && extras.size() == 1) out.put(sobrou.get(0), out.get(extras.get(0)));
                    break;
                }
                if (resp != null && resp.getStatusCode().value() == 400) {
                    Set<String> citadas = new LinkedHashSet<>();
                    for (JsonNode msg : root.path("errorMessages")) {
                        Matcher m = CHAVE.matcher(msg.asText(""));
                        while (m.find()) citadas.add(m.group().toUpperCase(Locale.ROOT));
                    }
                    if (citadas.isEmpty() || !lote.removeIf(citadas::contains)) break; // erro que não diz qual: desiste do lote
                    continue;
                }
                throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "O Jira não respondeu.");
            }
        }
        return out;
    }

    private JsonNode ler(String body) {
        try {
            return body == null ? objectMapper.createObjectNode() : objectMapper.readTree(body);
        } catch (Exception e) {
            return objectMapper.createObjectNode();
        }
    }
}

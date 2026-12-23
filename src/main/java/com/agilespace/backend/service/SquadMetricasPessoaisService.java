package com.agilespace.backend.service;

import com.agilespace.backend.domain.Squad;
import com.agilespace.backend.domain.SquadIssueSnapshot;
import com.agilespace.backend.domain.SquadMember;
import com.agilespace.backend.domain.SquadWorklogDay;
import com.agilespace.backend.domain.User;
import com.agilespace.backend.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Duas métricas que qualquer membro da squad lê, sem expor colega:
 * <ul>
 *   <li><b>O que está comigo?</b> — só os itens atribuídos a quem pergunta, as horas dele e o que está fora do normal
 *       neles. Serve ao dev, ao QA e a quem mais tenha itens na sprint.</li>
 *   <li><b>Estamos estimando bem?</b> — estimado x lançado nos itens concluídos da sprint, no agregado (sem nomes).
 *       Serve ao PL, ao Agile Master e ao time para calibrar as próximas estimativas.</li>
 * </ul>
 * Só lê o que o Sync já guardou no banco; não chama o Jira.
 */
@Service
@RequiredArgsConstructor
public class SquadMetricasPessoaisService {

    static final ZoneId ZONE = ZoneId.of("America/Sao_Paulo");
    /** Carga acima disso (horas restantes ÷ horas livres até o fim) = sobrecarga; abaixo de LOAD_FREE = folga. */
    static final double LOAD_OVER = SquadCockpitService.LOAD_OVER, LOAD_HIGH = SquadCockpitService.LOAD_HIGH, LOAD_FREE = SquadCockpitService.LOAD_FREE;
    /** Faixa em que o lançado "bate" com o estimado: ±20%. */
    static final double FAIXA_PCT = 20;
    /** Menos itens concluídos que isso não dá base para concluir nada. */
    static final int AMOSTRA_MINIMA = 5;
    static final int MAX_DESVIOS = 5;

    private final SquadService squadService;
    private final SquadAccessService accessService;
    private final SquadCockpitService cockpitService;
    private final UserRepository userRepository;

    // ---------------------------------------------------------------- O que está comigo?

    public record MeuItem(String chave, String titulo, String tipo, String status, String categoria, Double estimativaHoras,
                          Double restanteHoras, Double lancadoHoras, List<String> foraDoNormal) {}

    public record MeuTrabalho(String sprintId, String sprintNome, boolean contaJiraCadastrada, boolean temHoras, int aFazer,
                              int emAndamento, int concluidos, Double horasLancadas, Double horasRestantes,
                              Double horasLivres, Double cargaPercentual, String sinal, int diasUteisRestantes,
                              List<MeuItem> itens, String leitura) {}

    public MeuTrabalho meuTrabalho(String squadId, String userId, String role) {
        return meuTrabalho(squadId, userId, role, LocalDate.now(ZONE));
    }

    MeuTrabalho meuTrabalho(String squadId, String userId, String role, LocalDate today) {
        requireMembro(squadId, userId, role);
        Squad squad = squad(squadId);
        String jira = userRepository.findById(userId).map(User::getJiraAccountId).filter(j -> !j.isBlank()).map(String::trim).orElse(null);
        // Carrega o grupo inteiro (roster e horas) mas devolve só o que é desta pessoa.
        SquadCockpitService.Inputs in = cockpitService.loadInputs(squad, squadId, true, today);
        if (jira == null) {
            return new MeuTrabalho(in.sprintId(), in.sprintNome(), false, false, 0, 0, 0, null, null, null, null, null, 0, List.of(),
                    "Conecte o seu Jira em Meu perfil › Jira para ver os seus itens.");
        }
        return computeMeuTrabalho(in, jira);
    }

    static MeuTrabalho computeMeuTrabalho(SquadCockpitService.Inputs in, String jira) {
        String acc = jira.toLowerCase(Locale.ROOT);
        Map<String, List<String>> alertas = new LinkedHashMap<>();
        for (SquadDiscrepanciasService.Item d : SquadDiscrepanciasService.detectar(in)) {
            if (d.responsavelId() == null || !acc.equals(d.responsavelId().trim().toLowerCase(Locale.ROOT))) continue;
            alertas.computeIfAbsent(d.chave(), k -> new ArrayList<>()).add(SquadDiscrepanciasService.titulo(d.tipo()));
        }

        List<SquadIssueSnapshot> meus = new ArrayList<>();
        for (SquadIssueSnapshot s : in.issues()) {
            if (s.getAssigneeId() != null && acc.equals(s.getAssigneeId().trim().toLowerCase(Locale.ROOT))) meus.add(s);
        }
        meus.sort(Comparator.comparingInt((SquadIssueSnapshot s) -> ordem(s.getStatusCategory())).thenComparing(SquadIssueSnapshot::getJiraKey));

        int aFazer = 0, andamento = 0, feitos = 0;
        double restante = 0;
        Map<String, Long> restantes = HorasUnicas.restante(in.issues());
        List<MeuItem> itens = new ArrayList<>();
        for (SquadIssueSnapshot s : meus) {
            boolean done = "done".equals(s.getStatusCategory());
            if (done) feitos++; else if ("indeterminate".equals(s.getStatusCategory())) andamento++; else aFazer++;
            Long rem = s.getRemainingSec() == null && s.getOwnRemainingSec() == null ? null : restantes.get(s.getJiraKey());
            if (!done && rem != null) restante += SquadCockpitService.hours(rem);
            itens.add(new MeuItem(s.getJiraKey(), s.getTitle() != null ? s.getTitle() : s.getJiraKey(), s.getType(), s.getStatus(),
                    s.getStatusCategory(), horas(s.getEstimateSec()), done || rem == null ? null : horas(rem), horas(s.getLoggedSec()),
                    alertas.getOrDefault(s.getJiraKey(), List.of())));
        }

        List<LocalDate> days = SquadCockpitService.sprintDays(in);
        List<LocalDate> left = days.stream().filter(d -> !d.isBefore(in.today())).toList(); // hoje também conta
        SquadMember me = in.roster().stream().filter(m -> m.getJiraAccountId() != null && acc.equals(m.getJiraAccountId().trim().toLowerCase(Locale.ROOT)))
                .findFirst().orElse(null);
        Double lancado = null, livres = null, carga = null;
        String sinal = null;
        if (me != null) {
            double logged = 0;
            for (SquadWorklogDay w : in.worklogs()) {
                if (w.getAuthorId() == null || !acc.equals(w.getAuthorId().trim().toLowerCase(Locale.ROOT))) continue;
                if (w.getWorkDay() == null || w.getWorkDay().isAfter(in.today())) continue;
                if (in.sprintStart() != null && w.getWorkDay().isBefore(in.sprintStart())) continue;
                logged += w.getSeconds() / 3600.0;
            }
            lancado = SquadCockpitService.round1(logged);
            double cap = me.getCapacityHoursPerDay() != null ? me.getCapacityHoursPerDay() : in.defaultCapacity();
            int free = 0;
            for (LocalDate d : left) if (!in.calendar().isAbsent(acc, d)) free++;
            livres = SquadCockpitService.round1(cap * free);
            if (cap * free > 0 && aFazer + andamento > 0) {
                carga = SquadCockpitService.round1(restante * 100 / (cap * free));
                sinal = carga > LOAD_OVER ? "sobrecarga" : carga > LOAD_HIGH ? "carga alta" : carga < LOAD_FREE ? "folga" : "no ritmo";
            }
        }
        return new MeuTrabalho(in.sprintId(), in.sprintNome(), true, me != null, aFazer, andamento, feitos, lancado,
                SquadCockpitService.round1(restante), livres, carga, sinal, left.size(), itens,
                leituraMeuTrabalho(meus.size(), aFazer + andamento, restante, livres, carga, sinal, alertas.size(), left.size()));
    }

    static String leituraMeuTrabalho(int total, int abertos, double restante, Double livres, Double carga, String sinal, int comAlerta, int diasRestantes) {
        if (total == 0) return "Você não tem itens atribuídos na sprint ativa.";
        if (abertos == 0) return "Tudo o que está com você na sprint já foi concluído.";
        StringBuilder sb = new StringBuilder();
        sb.append(abertos).append(abertos == 1 ? " item seu em aberto" : " itens seus em aberto");
        if (restante > 0) sb.append(", ").append(fmt(restante)).append(" h restantes");
        if (livres != null && carga != null) {
            sb.append(" para ").append(fmt(livres)).append(" h livres até o fim da sprint (").append(diasRestantes)
                    .append(diasRestantes == 1 ? " dia útil)" : " dias úteis)");
            if ("sobrecarga".equals(sinal)) sb.append(": não cabe. Vale conversar com a liderança sobre o que sai ou o que pode ser dividido");
            else if ("carga alta".equals(sinal)) sb.append(": passa um pouco do que cabe");
            else if ("folga".equals(sinal)) sb.append(": há folga para ajudar outro item");
            else sb.append(": no ritmo");
        }
        sb.append('.');
        if (comAlerta > 0) sb.append(' ').append(comAlerta).append(comAlerta == 1 ? " item tem" : " itens têm").append(" algo fora do normal (marcado abaixo).");
        return sb.toString();
    }

    private static int ordem(String cat) {
        return "indeterminate".equals(cat) ? 0 : "new".equals(cat) ? 1 : 2;
    }

    // ---------------------------------------------------------------- Estamos estimando bem?

    public record PorTipo(String tipo, int itens, Double estimadoHoras, Double lancadoHoras, Double razaoPercentual) {}

    public record Desvio(String chave, String titulo, String tipo, Double estimadoHoras, Double lancadoHoras, Double razaoPercentual) {}

    public record Precisao(String sprintId, String sprintNome, String geradoEm, int concluidos, int considerados, int semHorasLancadas,
                           int semEstimativa, Double estimadoHoras, Double lancadoHoras, Double razaoPercentual, int noAlvo,
                           int acima, int abaixo, boolean amostraSuficiente, List<PorTipo> porTipo, List<Desvio> maioresDesvios,
                           String leitura) {}

    public Precisao precisao(String squadId, String userId, String role) {
        return precisao(squadId, userId, role, LocalDate.now(ZONE));
    }

    Precisao precisao(String squadId, String userId, String role, LocalDate today) {
        requireMembro(squadId, userId, role);
        Squad squad = squad(squadId);
        return computePrecisao(cockpitService.loadInputs(squad, squadId, false, today));
    }

    static Precisao computePrecisao(SquadCockpitService.Inputs in) {
        int concluidos = 0, semHoras = 0, semEst = 0, noAlvo = 0, acima = 0, abaixo = 0;
        double est = 0, lan = 0;
        Map<String, double[]> tipos = new LinkedHashMap<>(); // [itens, est, lan]
        List<Desvio> desvios = new ArrayList<>();
        Map<String, Long> estimativas = HorasUnicas.estimativa(in.issues()), lancados = HorasUnicas.lancado(in.issues());
        for (SquadIssueSnapshot s : in.issues()) {
            if (!"done".equals(s.getStatusCategory())) continue;
            if (SquadDiscrepanciasService.itemDeGestao(s.getTitle())) continue;
            long estSec = estimativas.getOrDefault(s.getJiraKey(), 0L), lanSec = lancados.getOrDefault(s.getJiraKey(), 0L);
            // História sem hora própria: quem mede a precisão são as subtarefas dela.
            boolean totalDoJira = (s.getEstimateSec() != null && s.getEstimateSec() > 0) || (s.getLoggedSec() != null && s.getLoggedSec() > 0);
            if (estSec == 0 && lanSec == 0 && totalDoJira) continue;
            concluidos++;
            boolean temEst = estSec > 0;
            boolean temLan = lanSec > 0;
            if (!temEst) { semEst++; continue; }
            if (!temLan) { semHoras++; continue; }
            double e = SquadCockpitService.hours(estSec);
            double l = SquadCockpitService.hours(lanSec);
            est += e;
            lan += l;
            double pct = l * 100 / e;
            if (pct > 100 + FAIXA_PCT) acima++; else if (pct < 100 - FAIXA_PCT) abaixo++; else noAlvo++;
            double[] t = tipos.computeIfAbsent(s.getType() == null || s.getType().isBlank() ? "Outros" : s.getType(), k -> new double[3]);
            t[0]++; t[1] += e; t[2] += l;
            if (Math.abs(pct - 100) > FAIXA_PCT) desvios.add(new Desvio(s.getJiraKey(), s.getTitle() != null ? s.getTitle() : s.getJiraKey(), s.getType(),
                    SquadCockpitService.round1(e), SquadCockpitService.round1(l), SquadCockpitService.round1(pct)));
        }
        int considerados = noAlvo + acima + abaixo;
        desvios.sort(Comparator.comparingDouble((Desvio d) -> Math.abs(d.lancadoHoras() - d.estimadoHoras())).reversed());
        List<Desvio> top = desvios.size() > MAX_DESVIOS ? new ArrayList<>(desvios.subList(0, MAX_DESVIOS)) : desvios;
        List<PorTipo> porTipo = new ArrayList<>();
        for (Map.Entry<String, double[]> e : tipos.entrySet()) {
            double[] t = e.getValue();
            porTipo.add(new PorTipo(e.getKey(), (int) t[0], SquadCockpitService.round1(t[1]), SquadCockpitService.round1(t[2]),
                    t[1] > 0 ? SquadCockpitService.round1(t[2] * 100 / t[1]) : null));
        }
        porTipo.sort(Comparator.comparingInt(PorTipo::itens).reversed());
        Double razao = est > 0 ? SquadCockpitService.round1(lan * 100 / est) : null;
        boolean suficiente = considerados >= AMOSTRA_MINIMA;
        return new Precisao(in.sprintId(), in.sprintNome(), Instant.now().toString(), concluidos, considerados, semHoras, semEst,
                considerados == 0 ? null : SquadCockpitService.round1(est), considerados == 0 ? null : SquadCockpitService.round1(lan),
                razao, noAlvo, acima, abaixo, suficiente, porTipo, top,
                leituraPrecisao(concluidos, considerados, semHoras, semEst, razao, noAlvo, acima, abaixo, suficiente));
    }

    static String leituraPrecisao(int concluidos, int considerados, int semHoras, int semEst, Double razao, int noAlvo, int acima, int abaixo, boolean suficiente) {
        if (concluidos == 0) return "Nenhum item da sprint ativa foi concluído ainda. Volte depois das primeiras entregas.";
        if (considerados == 0) {
            return "Nenhum item concluído tem estimativa e horas lançadas ao mesmo tempo, então não dá para comparar. Sem horas lançadas: "
                    + semHoras + "; sem estimativa: " + semEst + ".";
        }
        StringBuilder sb = new StringBuilder();
        if (!suficiente) {
            sb.append("Só ").append(considerados).append(considerados == 1 ? " item concluído tem" : " itens concluídos têm")
                    .append(" estimativa e horas lançadas (menos de ").append(AMOSTRA_MINIMA).append("): ainda não dá para concluir. ");
        }
        sb.append("Nos itens concluídos, o lançado foi ").append(fmt(razao)).append("% do estimado");
        if (razao != null) {
            if (razao > 100 + FAIXA_PCT) sb.append(": a squad costuma estimar a menos, então as próximas estimativas podem subir");
            else if (razao < 100 - FAIXA_PCT) sb.append(": a squad costuma estimar a mais, e há folga escondida nas estimativas");
            else sb.append(": a estimativa está perto do real");
        }
        sb.append(". ").append(noAlvo).append(" no alvo (±").append((int) FAIXA_PCT).append("%), ").append(acima).append(" acima, ")
                .append(abaixo).append(" abaixo.");
        if (semHoras > 0) sb.append(' ').append(semHoras).append(semHoras == 1 ? " item concluído ficou" : " itens concluídos ficaram").append(" de fora por não ter horas lançadas.");
        if (semEst > 0) sb.append(' ').append(semEst).append(semEst == 1 ? " item concluído ficou" : " itens concluídos ficaram").append(" de fora por não ter estimativa.");
        return sb.toString();
    }

    // ---------------------------------------------------------------- apoio

    private static Double horas(Long sec) {
        return sec == null ? null : Math.round(sec / 360.0) / 10.0;
    }

    private static String fmt(Double v) {
        if (v == null) return "?";
        return v == Math.floor(v) ? String.valueOf(v.longValue()) : String.valueOf(v).replace('.', ',');
    }

    private static String fmt(double v) {
        return fmt(Double.valueOf(v));
    }

    private Squad squad(String squadId) {
        return squadService.getSquad(squadId).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Squad sem configuração."));
    }

    private void requireMembro(String squadId, String userId, String role) {
        if (!accessService.matchesSquad(squadId, userId, role)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Acesso restrito a membros desta squad.");
        }
    }
}

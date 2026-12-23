package com.agilespace.backend.service;

import com.agilespace.backend.domain.Squad;
import com.agilespace.backend.domain.SquadDailySnapshot;
import com.agilespace.backend.domain.SquadMember;
import com.agilespace.backend.repository.SquadDailySnapshotRepository;
import com.agilespace.backend.repository.SquadMemberRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

/**
 * Cartões do Resumo da squad ("Meu painel"). Todo número sai dos retratos diários da squad e toda conclusão é um
 * texto montado por regra, nunca por IA. Sem retrato do dia não há zero inventado: o cartão volta {@code sem-dado}.
 * Todos os cartões têm a mesma forma de resposta ({@link Card}).
 */
@Service
@RequiredArgsConstructor
public class SquadResumoService {

    public static final String SEM_DADO = "sem-dado";
    public static final String OK = "ok";
    private static final DateTimeFormatter BR = DateTimeFormatter.ofPattern("dd/MM");

    private final SquadDailySnapshotRepository snapshots;
    private final SquadCalendarService calendarService;
    private final SquadMemberRepository memberRepository;
    private final com.agilespace.backend.repository.SquadIssueSnapshotRepository issues;

    /** Cartão do catálogo: direção diz o que é melhor (maior, menor ou nenhum) e {@code soLideranca} esconde horas. */
    public enum Direction { HIGHER, LOWER, NEUTRAL }

    public record Def(String id, String titulo, String unidade, Direction direction, boolean soLideranca,
                      Function<SquadDailySnapshot, Double> read) { }

    public record Variacao(Double ontem, Double sprintAnterior) { }

    public record Meta(Double valor, String dono, String semaforo) { }

    public record Item(String rotulo, Double valor, Double variacao) { }

    public record Card(String id, String titulo, String estado, Double valor, String unidade, String janela,
                       String conclusao, Variacao variacao, Meta meta, List<Item> itens) { }

    public record Ausente(String nome, String motivo) { }

    public record Ausencias(String data, String feriado, List<Ausente> pessoas) { }

    private static Double n(Integer v) {
        return v == null ? null : v.doubleValue();
    }

    static final Map<String, Def> CATALOG = new java.util.LinkedHashMap<>();
    static {
        add(new Def("concluidos", "Itens concluídos", "itens", Direction.HIGHER, false, s -> n(s.getDoneIssues())));
        add(new Def("em-andamento", "Em andamento", "itens", Direction.NEUTRAL, false, s -> n(s.getInProgressIssues())));
        add(new Def("parados", "Itens parados", "itens", Direction.LOWER, false, s -> n(s.getStaleIssues())));
        add(new Def("bugs", "Bugs na sprint", "itens", Direction.LOWER, false, s -> n(s.getBugIssues())));
        add(new Def("progresso-horas", "Horas concluídas", "%", Direction.HIGHER, true,
                s -> s.getScopeEstimateSec() == null || s.getScopeEstimateSec() <= 0 || s.getDoneEstimateSec() == null ? null
                        : Math.round(s.getDoneEstimateSec() * 1000.0 / s.getScopeEstimateSec()) / 10.0));
        add(new Def("horas", "Horas registradas", "h", Direction.HIGHER, true,
                s -> s.getLoggedSec() == null ? null : Math.round(s.getLoggedSec() / 360.0) / 10.0));
    }

    private static void add(Def d) {
        CATALOG.put(d.id(), d);
    }

    public static boolean isKnown(String cardId) {
        return CATALOG.containsKey(cardId);
    }

    /**
     * @param goal meta guardada para o cartão (só liderança recebe); {@code null} sem meta
     */
    public Card card(String squadId, String cardId, boolean leadership, LocalDate today, Integer sprintDays, LocalDate sprintStart, Double goal, String owner) {
        Def def = CATALOG.get(cardId);
        if (def == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Cartão desconhecido.");
        if (def.soLideranca() && !leadership) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Este cartão é só da liderança da squad.");
        }
        List<SquadDailySnapshot> series = serie(squadId, today);
        return compute(def, series, today, sprintDays, sprintStart, leadership ? goal : null, leadership ? owner : null);
    }

    /** Os últimos 60 dias, com os dias da conta antiga já sem horas em dobro. */
    private List<SquadDailySnapshot> serie(String squadId, LocalDate today) {
        List<SquadDailySnapshot> dias = snapshots
                .findBySquadIdAndSnapshotDateGreaterThanEqualOrderBySnapshotDateAsc(squadId, today.minusDays(60).toString());
        if (dias.stream().allMatch(d -> Boolean.TRUE.equals(d.getHorasUnicas()))) return dias;
        return HorasUnicas.historico(dias, issues.findBySquadId(squadId));
    }

    /** Conta pura (testável): {@code sprintDays} é o tamanho da sprint em dias corridos, ou {@code null} se não há plano. */
    static Card compute(Def def, List<SquadDailySnapshot> series, LocalDate today, Integer sprintDays, Double goal, String owner) {
        return compute(def, series, today, sprintDays, null, goal, owner);
    }

    /**
     * {@code sprintStart} (quando conhecido) impede que "vs. dia anterior" atravesse a virada de sprint: um retrato
     * de antes do início, ou de outra sprint, não é o dia anterior desta. Sem retrato anterior na sprint, fica sem dado.
     */
    static Card compute(Def def, List<SquadDailySnapshot> series, LocalDate today, Integer sprintDays, LocalDate sprintStart, Double goal, String owner) {
        SquadDailySnapshot current = null;
        int idx = -1;
        for (int i = 0; i < series.size(); i++) {
            SquadDailySnapshot s = series.get(i);
            LocalDate d = parse(s.getSnapshotDate());
            if (d != null && !d.isAfter(today) && def.read().apply(s) != null) {
                current = s;
                idx = i;
            }
        }
        if (current == null) {
            return new Card(def.id(), def.titulo(), SEM_DADO, null, def.unidade(), "hoje",
                    "Sem dado: a squad ainda não tem retrato diário da sprint.", new Variacao(null, null), null, List.of());
        }
        LocalDate curDate = parse(current.getSnapshotDate());
        double value = def.read().apply(current);

        Double prev = null;
        for (int i = idx - 1; i >= 0; i--) {
            SquadDailySnapshot before = series.get(i);
            if (outraSprint(before, current, sprintStart, curDate)) break;
            Double v = def.read().apply(before);
            if (v != null) {
                prev = v;
                break;
            }
        }
        Double dOntem = prev == null ? null : round(value - prev);

        Double dSprint = null;
        if (sprintDays != null && sprintDays > 0) {
            LocalDate target = curDate.minusDays(sprintDays);
            for (SquadDailySnapshot s : series) {
                LocalDate d = parse(s.getSnapshotDate());
                Double v = def.read().apply(s);
                if (d != null && v != null && d.equals(target)) {
                    dSprint = round(value - v);
                    break;
                }
            }
        }

        Meta meta = null;
        if (goal != null && def.direction() != Direction.NEUTRAL) {
            meta = new Meta(goal, owner == null || owner.isBlank() ? null : owner.trim(), semaforo(def.direction(), value, goal));
        }
        String janela = curDate.equals(today) ? "hoje" : "até " + curDate.format(BR);
        return new Card(def.id(), def.titulo(), OK, value, def.unidade(), janela,
                conclusao(def, value, dOntem, dSprint, curDate.equals(today) ? null : curDate),
                new Variacao(dOntem, dSprint), meta, List.of());
    }

    private static boolean outraSprint(SquadDailySnapshot before, SquadDailySnapshot current, LocalDate sprintStart, LocalDate curDate) {
        String a = before.getSprintId();
        String b = current.getSprintId();
        if (a != null && b != null && !a.equals(b)) return true;
        LocalDate d = parse(before.getSnapshotDate());
        if (sprintStart == null || d == null) return false;
        if (d.isBefore(sprintStart) && !curDate.isBefore(sprintStart)) return true;
        // No dia da virada o retrato sem sprintId (anterior à V114) pode ser da sprint velha: não dá para confiar nele.
        return a == null && d.equals(sprintStart) && curDate.isAfter(sprintStart);
    }

    /** Verde dentro da meta; amarelo até 20% (maior melhor) ou 25% (menor melhor, no mínimo 1) fora; vermelho além. */
    static String semaforo(Direction dir, double value, double goal) {
        if (dir == Direction.HIGHER) {
            if (value >= goal) return "verde";
            return value >= goal * 0.8 ? "amarelo" : "vermelho";
        }
        if (value <= goal) return "verde";
        return value <= goal + Math.max(1, Math.ceil(goal * 0.25)) ? "amarelo" : "vermelho";
    }

    static String conclusao(Def def, double value, Double dOntem, Double dSprint, LocalDate staleSince) {
        StringBuilder sb = new StringBuilder(fmt(value)).append(' ').append(def.unidade());
        sb.append(staleSince == null ? " hoje" : " (último dado de " + staleSince.format(BR) + ")");
        List<String> parts = new ArrayList<>();
        if (dOntem != null) parts.add(compare(dOntem, "o dia anterior"));
        if (dSprint != null) parts.add(compare(dSprint, "o mesmo dia da sprint anterior"));
        if (!parts.isEmpty()) sb.append(", ").append(String.join(" e ", parts));
        return sb.append('.').toString();
    }

    private static String compare(double delta, String base) {
        if (delta == 0) return base.startsWith("o ") ? "igual ao " + base.substring(2) : "igual a " + base;
        return fmt(Math.abs(delta)) + (delta > 0 ? " a mais que " : " a menos que ") + base;
    }

    private static String fmt(double v) {
        return v == Math.rint(v) ? String.valueOf((long) v) : String.format(Locale.forLanguageTag("pt-BR"), "%.1f", v);
    }

    private static double round(double v) {
        return Math.round(v * 10.0) / 10.0;
    }

    private static LocalDate parse(String s) {
        try {
            return s == null ? null : LocalDate.parse(s);
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** "O que mudou desde ontem": uma linha por indicador do catálogo, sem as horas para quem não é liderança. */
    public Card mudancas(String squadId, boolean leadership, LocalDate today, Integer sprintDays, LocalDate sprintStart) {
        List<SquadDailySnapshot> series = serie(squadId, today);
        List<Item> itens = new ArrayList<>();
        for (Def def : CATALOG.values()) {
            if (def.soLideranca() && !leadership) continue;
            Card c = compute(def, series, today, sprintDays, sprintStart, null, null);
            if (SEM_DADO.equals(c.estado()) || c.variacao().ontem() == null) continue;
            itens.add(new Item(def.titulo(), c.valor(), c.variacao().ontem()));
        }
        if (itens.isEmpty()) {
            return new Card("mudou-ontem", "O que mudou desde ontem", SEM_DADO, null, "", "hoje",
                    "Sem dado: ainda não há dois retratos diários para comparar.", new Variacao(null, null), null, List.of());
        }
        long moved = itens.stream().filter(i -> i.variacao() != 0).count();
        String text = moved == 0 ? "Nada mudou nos indicadores desde o dia anterior."
                : moved + (moved == 1 ? " indicador mudou" : " indicadores mudaram") + " desde o dia anterior.";
        return new Card("mudou-ontem", "O que mudou desde ontem", OK, (double) moved, "indicadores", "hoje", text,
                new Variacao(null, null), null, itens);
    }

    /** Quem está fora hoje (feriado ou ausência do dia inteiro). O motivo só vai para a liderança; nunca conta nem e-mail. */
    public Ausencias foraHoje(String squadId, boolean leadership, LocalDate today) {
        SquadCalendarService.Calendar cal = calendarService.forSquad(squadId, today, today);
        String feriado = cal.isHoliday(today) ? cal.holidayLabel(today) : null;
        List<Ausente> out = new ArrayList<>();
        if (feriado == null) {
            for (SquadMember m : memberRepository.findBySquadIdOrderByDisplayNameAsc(squadId)) {
                if (m.getJiraAccountId() == null || Boolean.FALSE.equals(m.getInTeam())) continue;
                String reason = cal.absenceOf(m.getJiraAccountId().toLowerCase(Locale.ROOT), today);
                if (reason == null) continue;
                out.add(new Ausente(m.getDisplayName() == null ? "Pessoa do time" : m.getDisplayName(),
                        leadership && !reason.isBlank() ? reason : null));
            }
        }
        return new Ausencias(today.toString(), feriado, out);
    }

    /** Início da sprint ativa, para o "dia anterior" não atravessar a virada de sprint. */
    public Optional<LocalDate> sprintStart(Squad squad) {
        return calendarService.sprintDates(squad).map(SquadCalendarService.SprintDates::start);
    }

    /** Tamanho da sprint ativa em dias corridos, para achar "o mesmo dia da sprint anterior". */
    public Optional<Integer> sprintDays(Squad squad) {
        return calendarService.sprintDates(squad).map(d -> (int) (d.end().toEpochDay() - d.start().toEpochDay()) + 1);
    }
}

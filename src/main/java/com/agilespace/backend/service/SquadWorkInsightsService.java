package com.agilespace.backend.service;

import com.agilespace.backend.domain.Squad;
import com.agilespace.backend.domain.SquadIssueSnapshot;
import com.agilespace.backend.dto.AcompanhamentoDto.RiskView;
import com.agilespace.backend.dto.AcompanhamentoDto.SprintInfo;
import com.agilespace.backend.dto.AcompanhamentoDto.SprintProgress;
import com.agilespace.backend.dto.AcompanhamentoDto.SprintWork;
import com.agilespace.backend.repository.SquadIssueSnapshotRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Lê o que o Jira já trouxe para a sprint ativa da squad (tabela de tarefas da sprint, sem ir ao Jira de novo) e
 * responde duas perguntas da liderança: quanto cada pessoa estimou e lançou nas tarefas que entregou, e quais entregas
 * dependem de uma pessoa só. Nada aqui é nota: são números e avisos.
 *
 * <p>A tarefa-pai guarda a soma das subtarefas, então só as tarefas "folha" (que não são pai de ninguém) entram nas
 * contas, para não contar o mesmo trabalho duas vezes.
 */
@Service
@Slf4j
public class SquadWorkInsightsService {

    /** Entrega só vira aviso com pelo menos isto de trabalho restante (horas) ou, sem estimativa, tantas tarefas abertas. */
    static final double RISK_MIN_REMAINING_HOURS = 8.0;
    static final int RISK_MIN_OPEN_WITHOUT_ESTIMATE = 3;
    static final int RISK_OWNER_SHARE_PERCENT = 80;

    private final SquadIssueSnapshotRepository snapshotRepository;

    public SquadWorkInsightsService(SquadIssueSnapshotRepository snapshotRepository) {
        this.snapshotRepository = snapshotRepository;
    }

    /**
     * {@code sprint == null}: a squad não tem sprint ativa lida ou a leitura falhou; a tela esconde o bloco.
     * {@code squadWork}: as mesmas contas somando a squad toda (inclui tarefas sem responsável).
     */
    public record Insights(SprintInfo sprint, Map<String, SprintWork> byAccount, List<RiskView> risks, SprintWork squadWork) {
        static Insights none() {
            return new Insights(null, Map.of(), List.of(), null);
        }
    }

    public Insights forSquad(Squad squad) {
        if (squad == null || squad.getId() == null || squad.getActiveSprintId() == null || squad.getActiveSprintId().isBlank()) {
            return Insights.none();
        }
        try {
            List<SquadIssueSnapshot> rows = snapshotRepository.findBySquadIdAndSprintId(squad.getId(), squad.getActiveSprintId());
            return compute(rows, null);
        } catch (RuntimeException e) {
            // Falha aqui não pode derrubar a tabela de horas.
            log.warn("[acompanhamento] sprint de {} não lida: {}", squad.getId(), e.getMessage());
            return Insights.none();
        }
    }

    static Insights compute(List<SquadIssueSnapshot> rows, String sprintName) {
        if (rows == null || rows.isEmpty()) return Insights.none();

        Set<String> parents = new HashSet<>();
        for (SquadIssueSnapshot r : rows) {
            if (notBlank(r.getParentKey())) parents.add(r.getParentKey());
        }
        List<SquadIssueSnapshot> leaves = rows.stream().filter(r -> !parents.contains(r.getJiraKey())).toList();

        Map<String, Acc> perAccount = new LinkedHashMap<>();
        Acc whole = new Acc();
        for (SquadIssueSnapshot r : leaves) {
            whole.add(r);
            if (!notBlank(r.getAssigneeId())) continue;
            perAccount.computeIfAbsent(r.getAssigneeId().toLowerCase(Locale.ROOT), k -> new Acc()).add(r);
        }
        Map<String, SprintWork> byAccount = new HashMap<>();
        perAccount.forEach((id, a) -> byAccount.put(id, a.toWork()));

        String syncedAt = rows.stream().map(SquadIssueSnapshot::getSyncedAt).filter(SquadWorkInsightsService::notBlank)
                .max(Comparator.naturalOrder()).orElse(null);
        String name = notBlank(sprintName) ? sprintName : rows.stream().map(SquadIssueSnapshot::getSprintName)
                .filter(SquadWorkInsightsService::notBlank).findFirst().orElse(null);
        return new Insights(new SprintInfo(name, syncedAt), byAccount, risks(leaves), whole.toWork());
    }

    /** Um dia útil de capacidade de quem tem capacidade cadastrada (para somar o que ainda cabe na sprint). */
    public record Capacity(String accountIdLower, Double hoursPerDay) { }

    /**
     * Andamento da sprint: dias úteis (sem sábado, domingo nem feriado da squad) passados e restantes, quanto do
     * trabalho estimado já foi entregue e quanta capacidade resta. Hoje conta como dia que falta (ainda está aberto).
     * Sem datas do plano, só o trabalho vem preenchido.
     */
    public static SprintProgress progress(LocalDate today, LocalDate start, LocalDate end, SprintWork work,
                                          List<Capacity> people, SquadCalendarService.Calendar cal) {
        if (work == null) return null;
        Integer donePercent = null;
        double base = work.doneEstimateHours() + work.openRemainingHours();
        if (base > 0) donePercent = (int) Math.round(work.doneEstimateHours() * 100.0 / base);
        if (start == null || end == null) {
            return new SprintProgress(null, null, null, null, null, null, donePercent, work, null);
        }
        List<LocalDate> all = SquadCalendarService.workingDays(start, end, cal);
        int total = all.size();
        int elapsed = (int) all.stream().filter(d -> d.isBefore(today)).count();
        List<LocalDate> remainingDays = all.stream().filter(d -> !d.isBefore(today)).toList();
        Integer timePercent = total > 0 ? (int) Math.round(elapsed * 100.0 / total) : null;

        Double capacity = null;
        for (Capacity c : people) {
            if (c.hoursPerDay() == null || c.hoursPerDay() <= 0) continue;
            long present = remainingDays.stream().filter(d -> !cal.isAbsent(c.accountIdLower(), d)).count();
            capacity = (capacity == null ? 0.0 : capacity) + c.hoursPerDay() * present;
        }
        return new SprintProgress(start.toString(), end.toString(), total, elapsed, remainingDays.size(), timePercent,
                donePercent, work, capacity == null ? null : round(capacity));
    }

    /** Entregas (tarefa-pai) cujo trabalho que falta está quase todo com uma pessoa. */
    private static List<RiskView> risks(List<SquadIssueSnapshot> leaves) {
        Map<String, List<SquadIssueSnapshot>> byParent = new LinkedHashMap<>();
        for (SquadIssueSnapshot r : leaves) {
            if (!notBlank(r.getParentKey()) || "done".equals(r.getStatusCategory())) continue;
            byParent.computeIfAbsent(r.getParentKey(), k -> new ArrayList<>()).add(r);
        }
        List<RiskView> out = new ArrayList<>();
        byParent.forEach((parentKey, open) -> {
            if (open.size() < 2) return;
            boolean hoursBased = open.stream().anyMatch(r -> nz(r.getRemainingSec()) > 0);
            Map<String, Double> weightByOwner = new LinkedHashMap<>();
            Map<String, String> nameByOwner = new HashMap<>();
            double total = 0;
            for (SquadIssueSnapshot r : open) {
                String owner = notBlank(r.getAssigneeId()) ? r.getAssigneeId().toLowerCase(Locale.ROOT) : "";
                double w = hoursBased ? nz(r.getRemainingSec()) / 3600.0 : 1.0;
                weightByOwner.merge(owner, w, Double::sum);
                total += w;
                if (!owner.isEmpty()) nameByOwner.putIfAbsent(owner, notBlank(r.getAssigneeName()) ? r.getAssigneeName() : owner);
            }
            if (total < (hoursBased ? RISK_MIN_REMAINING_HOURS : RISK_MIN_OPEN_WITHOUT_ESTIMATE)) return;
            Map.Entry<String, Double> top = weightByOwner.entrySet().stream()
                    .filter(e -> !e.getKey().isEmpty()).max(Map.Entry.comparingByValue()).orElse(null);
            if (top == null) return;
            int share = (int) Math.round(top.getValue() * 100.0 / total);
            if (share < RISK_OWNER_SHARE_PERCENT) return;
            double remainingHours = hoursBased ? round(total) : 0;
            out.add(new RiskView(parentKey, open.get(0).getParentTitle(), top.getKey(), nameByOwner.get(top.getKey()),
                    remainingHours, open.size(), share));
        });
        // Ordem estável e sem ranking de pessoas: pela chave da entrega.
        out.sort(Comparator.comparing(RiskView::parentKey));
        return out;
    }

    private static final class Acc {
        int done, doneOver, doneNoEstimate, open, openNoEstimate;
        long doneEstimate, doneLogged, openRemaining;

        void add(SquadIssueSnapshot r) {
            long estimate = nz(r.getEstimateSec());
            long logged = nz(r.getLoggedSec());
            if ("done".equals(r.getStatusCategory())) {
                done++;
                if (estimate > 0) {
                    doneEstimate += estimate;
                    doneLogged += logged;
                    if (logged > estimate) doneOver++;
                } else {
                    doneNoEstimate++;
                }
            } else {
                open++;
                openRemaining += nz(r.getRemainingSec());
                if (estimate <= 0 && nz(r.getRemainingSec()) <= 0) openNoEstimate++;
            }
        }

        SprintWork toWork() {
            return new SprintWork(done, hours(doneEstimate), hours(doneLogged), doneOver, doneNoEstimate, open,
                    hours(openRemaining), openNoEstimate);
        }
    }

    private static long nz(Long v) {
        return v == null ? 0 : Math.max(0, v);
    }

    private static double hours(long seconds) {
        return round(seconds / 3600.0);
    }

    private static double round(double h) {
        return Math.round(h * 100.0) / 100.0;
    }

    private static boolean notBlank(String s) {
        return s != null && !s.isBlank();
    }
}

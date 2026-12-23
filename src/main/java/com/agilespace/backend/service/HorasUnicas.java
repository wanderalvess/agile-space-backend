package com.agilespace.backend.service;

import com.agilespace.backend.domain.SquadDailySnapshot;
import com.agilespace.backend.domain.SquadIssueSnapshot;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * Horas de um conjunto de itens sem contar a mesma hora duas vezes.
 *
 * O Jira manda na história a soma dela com as subtarefas (campos aggregate*). Somar história e subtarefas dobrava o
 * escopo, o entregue, o restante e o lançado da squad. Regra: item com subtarefa no conjunto vale só o que é dele;
 * item sem subtarefa no conjunto vale o total que o Jira informa. A soma bate com o total que o Jira mostra na história.
 */
final class HorasUnicas {

    private HorasUnicas() {}

    /** Segundos que cada item acrescenta à soma, por chave. */
    static <T> Map<String, Long> calcular(Collection<T> itens, Function<T, String> chave, Function<T, String> pai,
                                          Function<T, Long> total, Function<T, Long> proprio) {
        Map<String, Long> daChave = new HashMap<>();
        for (T i : itens) if (chave.apply(i) != null) daChave.put(chave.apply(i), nz(total.apply(i)));
        Map<String, Long> dasFilhas = new HashMap<>();
        for (T i : itens) {
            String p = pai.apply(i);
            if (p == null || p.isBlank() || p.equals(chave.apply(i)) || !daChave.containsKey(p)) continue;
            dasFilhas.merge(p, nz(total.apply(i)), Long::sum);
        }
        Map<String, Long> out = new HashMap<>();
        for (T i : itens) {
            String k = chave.apply(i);
            if (k == null) continue;
            Long filhas = dasFilhas.get(k);
            Long seu = proprio.apply(i);
            if (filhas == null) out.put(k, nz(total.apply(i)));
            else out.put(k, seu != null ? nz(seu) : Math.max(0, nz(total.apply(i)) - filhas));
        }
        return out;
    }

    static Map<String, Long> estimativa(Collection<SquadIssueSnapshot> itens) {
        return calcular(itens, SquadIssueSnapshot::getJiraKey, SquadIssueSnapshot::getParentKey,
                SquadIssueSnapshot::getEstimateSec, SquadIssueSnapshot::getOwnOriginalEstimateSec);
    }

    static Map<String, Long> restante(Collection<SquadIssueSnapshot> itens) {
        return calcular(itens, SquadIssueSnapshot::getJiraKey, SquadIssueSnapshot::getParentKey,
                SquadIssueSnapshot::getRemainingSec, SquadIssueSnapshot::getOwnRemainingSec);
    }

    static Map<String, Long> lancado(Collection<SquadIssueSnapshot> itens) {
        return calcular(itens, SquadIssueSnapshot::getJiraKey, SquadIssueSnapshot::getParentKey,
                SquadIssueSnapshot::getLoggedSec, s -> null);
    }

    static long soma(Map<String, Long> horas) {
        return horas.values().stream().mapToLong(Long::longValue).sum();
    }

    /** Soma só dos concluídos. As horas de cada um saem do conjunto inteiro, não só dos concluídos. */
    static long somaConcluidos(Collection<SquadIssueSnapshot> itens, Map<String, Long> horas) {
        return itens.stream().filter(s -> "done".equals(s.getStatusCategory()))
                .mapToLong(s -> horas.getOrDefault(s.getJiraKey(), 0L)).sum();
    }

    // ---- histórico diário gravado na conta antiga

    private record Fatores(double escopo, double entregue, double restante, double lancado) {}

    /**
     * Traz para a conta nova os dias gravados na antiga (sem a marca {@code horasUnicas}), sem mexer no banco: aplica a
     * proporção entre as duas contas nos itens que a sprint daquele dia tem guardados; sem itens dela, a proporção da
     * squad inteira. É aproximado, porque o dia guarda só o total. Dia já na conta nova volta igual.
     */
    static List<SquadDailySnapshot> historico(List<SquadDailySnapshot> dias, Collection<SquadIssueSnapshot> itens) {
        if (dias == null || dias.stream().allMatch(d -> Boolean.TRUE.equals(d.getHorasUnicas()))) return dias;
        Map<String, List<SquadIssueSnapshot>> porSprint = new HashMap<>();
        for (SquadIssueSnapshot i : itens) {
            if (i.getSprintId() != null) porSprint.computeIfAbsent(i.getSprintId(), k -> new ArrayList<>()).add(i);
        }
        Fatores geral = fatores(itens);
        Map<String, Fatores> cache = new HashMap<>();
        List<SquadDailySnapshot> out = new ArrayList<>(dias.size());
        for (SquadDailySnapshot d : dias) {
            if (Boolean.TRUE.equals(d.getHorasUnicas())) {
                out.add(d);
                continue;
            }
            List<SquadIssueSnapshot> daSprint = d.getSprintId() == null ? null : porSprint.get(d.getSprintId());
            Fatores f = daSprint == null ? geral : cache.computeIfAbsent(d.getSprintId(), k -> fatores(daSprint));
            out.add(d.toBuilder().scopeEstimateSec(vezes(d.getScopeEstimateSec(), f.escopo()))
                    .doneEstimateSec(vezes(d.getDoneEstimateSec(), f.entregue()))
                    .remainingSec(vezes(d.getRemainingSec(), f.restante()))
                    .loggedSec(vezes(d.getLoggedSec(), f.lancado())).build());
        }
        return out;
    }

    private static Fatores fatores(Collection<SquadIssueSnapshot> itens) {
        Map<String, Long> est = estimativa(itens);
        double escopo = razao(soma(est), itens.stream().mapToLong(s -> nz(s.getEstimateSec())).sum(), 1);
        double entregue = razao(somaConcluidos(itens, est), itens.stream().filter(s -> "done".equals(s.getStatusCategory()))
                .mapToLong(s -> nz(s.getEstimateSec())).sum(), escopo);
        return new Fatores(escopo, entregue,
                razao(soma(restante(itens)), itens.stream().mapToLong(s -> nz(s.getRemainingSec())).sum(), escopo),
                razao(soma(lancado(itens)), itens.stream().mapToLong(s -> nz(s.getLoggedSec())).sum(), escopo));
    }

    private static double razao(long nova, long antiga, double senao) {
        return antiga <= 0 ? senao : Math.min(1, (double) nova / antiga);
    }

    private static Long vezes(Long v, double f) {
        return v == null ? null : Math.round(v * f);
    }

    private static long nz(Long v) {
        return v == null ? 0 : Math.max(0, v);
    }
}

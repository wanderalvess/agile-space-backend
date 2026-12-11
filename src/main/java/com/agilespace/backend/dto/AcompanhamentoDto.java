package com.agilespace.backend.dto;

import java.util.List;

/**
 * Resposta de GET /api/me/acompanhamento: as horas lançadas no Jira, por pessoa e dia útil, das squads em que a pessoa
 * tem liderança. Uma chamada só para todas as squads. Ver docs/acompanhamento-api.md.
 *
 * <p>{@code hours} de cada pessoa tem uma posição por item de {@code days}; {@code null} = não foi possível ler o Jira
 * (nunca vira 0h por falha de leitura).
 */
public record AcompanhamentoDto(String generatedAt, String zone, List<String> days, List<SquadView> squads) {

    /** OK | STALE (dado antigo, a atualização falhou) | REFRESHING | NO_TOKEN | NO_JIRA | ERROR. */
    public record SquadView(String squadId, String name, String jiraProjectKey, String status, String asOf,
                            String message, List<PersonView> people, OutsidersView outsiders) { }

    /**
     * {@code habit}: DAILY (lança quase todo dia) | BATCH (lança em poucos dias, em lote) | IRREGULAR | NONE (nada no
     * período) | UNKNOWN. {@code zeroStreak}: dias úteis seguidos com 0h até o último dia da janela.
     */
    public record PersonView(String accountId, String name, Double capacityHoursPerDay, List<Double> hours,
                             double total, String habit, int zeroStreak) { }

    /** Horas lançadas nas tarefas da squad por quem não está no cadastro dela (e não foi excluído de propósito). */
    public record OutsidersView(double totalHours, List<OutsiderView> people) { }

    public record OutsiderView(String name, double hours) { }
}

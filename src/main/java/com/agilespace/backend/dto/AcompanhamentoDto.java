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
                            String message, List<PersonView> people, OutsidersView outsiders,
                            List<TypeHours> byType, SprintInfo sprint, List<RiskView> risks) {
        /** Sem leitura do Jira não há mistura de tipos, sprint nem risco para mostrar. */
        public SquadView(String squadId, String name, String jiraProjectKey, String status, String asOf,
                         String message, List<PersonView> people, OutsidersView outsiders) {
            this(squadId, name, jiraProjectKey, status, asOf, message, people, outsiders, List.of(), null, List.of());
        }
    }

    /** Horas lançadas por tipo de tarefa no período mostrado (ex.: Bug, Subtarefa). Tipo ausente vira "Sem tipo". */
    public record TypeHours(String type, double hours) { }

    /** Sprint ativa usada em "estimado x lançado" e nos riscos; {@code syncedAt} é de quando o Jira foi lido para ela. */
    public record SprintInfo(String name, String syncedAt) { }

    /**
     * Tarefas da sprint atual desta pessoa. "Entregues" = categoria concluída; só entra na comparação quem tem
     * estimativa. {@code doneOverEstimate}: entregues cujo lançado passou do estimado. Não é nota nem meta.
     */
    public record SprintWork(int doneIssues, double doneEstimateHours, double doneLoggedHours, int doneOverEstimate,
                             int doneWithoutEstimate, int openIssues, double openRemainingHours, int openWithoutEstimate) { }

    /**
     * Entrega (tarefa-pai) em que quase todo o trabalho que falta está com uma pessoa só. É um aviso para a liderança
     * pensar em apoio, não uma medida da pessoa.
     */
    public record RiskView(String parentKey, String parentTitle, String ownerAccountId, String ownerName,
                           double remainingHours, int openIssues, int ownerSharePercent) { }

    /**
     * {@code habit}: DAILY (lança quase todo dia) | BATCH (lança em poucos dias, em lote) | IRREGULAR | NONE (nada no
     * período) | UNKNOWN. {@code zeroStreak}: dias úteis seguidos com 0h até o último dia da janela.
     */
    public record PersonView(String accountId, String name, Double capacityHoursPerDay, List<Double> hours,
                             double total, String habit, int zeroStreak,
                             List<TypeHours> byType, SprintWork sprint, List<String> soleOwnerOf) {
        public PersonView(String accountId, String name, Double capacityHoursPerDay, List<Double> hours,
                          double total, String habit, int zeroStreak) {
            this(accountId, name, capacityHoursPerDay, hours, total, habit, zeroStreak, List.of(), null, List.of());
        }
    }

    /** Horas lançadas nas tarefas da squad por quem não está no cadastro dela (e não foi excluído de propósito). */
    public record OutsidersView(double totalHours, List<OutsiderView> people) { }

    public record OutsiderView(String name, double hours) { }
}

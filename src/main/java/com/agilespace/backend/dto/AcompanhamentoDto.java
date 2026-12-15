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
                            List<TypeHours> byType, SprintInfo sprint, List<RiskView> risks,
                            TrendView trend, SprintProgress progress, List<DayMark> holidays) {
        /** Sem leitura do Jira não há mistura de tipos, sprint, risco, tendência nem andamento para mostrar. */
        public SquadView(String squadId, String name, String jiraProjectKey, String status, String asOf,
                         String message, List<PersonView> people, OutsidersView outsiders) {
            this(squadId, name, jiraProjectKey, status, asOf, message, people, outsiders, List.of(), null, List.of(),
                    null, null, List.of());
        }

        /** Forma da V2 (sem tendência, andamento nem feriados). */
        public SquadView(String squadId, String name, String jiraProjectKey, String status, String asOf,
                         String message, List<PersonView> people, OutsidersView outsiders,
                         List<TypeHours> byType, SprintInfo sprint, List<RiskView> risks) {
            this(squadId, name, jiraProjectKey, status, asOf, message, people, outsiders, byType, sprint, risks,
                    null, null, List.of());
        }
    }

    /**
     * Marca de um dia em que não se espera lançamento. {@code kind}: HOLIDAY (feriado da squad, vindo do Sprint
     * Planner) | ABSENCE (ausência de dia inteiro da pessoa, vinda do Sprint Planner). {@code label}: nome do feriado
     * ou motivo da ausência (pode ser vazio). Em {@code SquadView.holidays} {@code day} diz de qual dia é a marca.
     */
    public record DayMark(String kind, String label, String day) {
        public static DayMark holiday(String label, String day) {
            return new DayMark("HOLIDAY", label, day);
        }

        public static DayMark absence(String label, String day) {
            return new DayMark("ABSENCE", label, day);
        }
    }

    /**
     * Soma da squad nos 5 dias úteis mais recentes contra os 5 anteriores. Só números da squad, nunca de pessoa.
     * {@code loggedDaysPercent}: dias com algum lançamento sobre os dias em que se esperava lançar (sem feriado nem
     * ausência); {@code null} se não houve nenhum dia esperado. Horas medem hábito de lançar, não produtividade.
     */
    public record TrendView(String currentFrom, String currentTo, String previousFrom, String previousTo,
                            double currentHours, double previousHours,
                            Integer currentLoggedDaysPercent, Integer previousLoggedDaysPercent) { }

    /**
     * Andamento da sprint ativa. Datas e dias úteis vêm do plano do Sprint Planner (sem plano, ficam nulos).
     * {@code work}: tarefas da squad inteira (inclui sem responsável). {@code workDonePercent}: estimativa entregue
     * sobre (entregue + restante); {@code timeElapsedPercent}: dias úteis já passados sobre o total.
     * {@code remainingCapacityHours}: capacidade diária de quem tem capacidade cadastrada vezes os dias úteis que
     * faltam (hoje incluso), sem as ausências lançadas; {@code null} se ninguém tem capacidade.
     */
    public record SprintProgress(String startDate, String endDate, Integer businessDaysTotal, Integer businessDaysElapsed,
                                 Integer businessDaysRemaining, Integer timeElapsedPercent, Integer workDonePercent,
                                 SprintWork work, Double remainingCapacityHours) { }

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
     * período) | AWAY (o período todo é feriado ou ausência) | UNKNOWN. {@code zeroStreak}: dias úteis seguidos com 0h até
     * o último dia da janela, sem contar feriados e ausências. {@code marks}: uma posição por item de {@code days}
     * ({@code null} = dia normal; lista vazia = sem calendário).
     */
    public record PersonView(String accountId, String name, Double capacityHoursPerDay, List<Double> hours,
                             double total, String habit, int zeroStreak,
                             List<TypeHours> byType, SprintWork sprint, List<String> soleOwnerOf,
                             List<DayMark> marks, String role) {
        public PersonView(String accountId, String name, Double capacityHoursPerDay, List<Double> hours,
                          double total, String habit, int zeroStreak) {
            this(accountId, name, capacityHoursPerDay, hours, total, habit, zeroStreak, List.of(), null, List.of(), List.of(), null);
        }

        /** Forma anterior (sem o papel). */
        public PersonView(String accountId, String name, Double capacityHoursPerDay, List<Double> hours,
                          double total, String habit, int zeroStreak,
                          List<TypeHours> byType, SprintWork sprint, List<String> soleOwnerOf, List<DayMark> marks) {
            this(accountId, name, capacityHoursPerDay, hours, total, habit, zeroStreak, byType, sprint, soleOwnerOf, marks, null);
        }

        /** Forma da V2 (sem marcas de feriado e ausência). */
        public PersonView(String accountId, String name, Double capacityHoursPerDay, List<Double> hours,
                          double total, String habit, int zeroStreak,
                          List<TypeHours> byType, SprintWork sprint, List<String> soleOwnerOf) {
            this(accountId, name, capacityHoursPerDay, hours, total, habit, zeroStreak, byType, sprint, soleOwnerOf, List.of(), null);
        }
    }

    /** Horas lançadas nas tarefas da squad por quem não está no cadastro dela (e não foi excluído de propósito). */
    public record OutsidersView(double totalHours, List<OutsiderView> people) { }

    public record OutsiderView(String name, double hours) { }
}

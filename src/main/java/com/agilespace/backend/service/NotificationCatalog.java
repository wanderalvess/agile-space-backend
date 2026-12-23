package com.agilespace.backend.service;

import java.util.List;
import java.util.Optional;

/**
 * Catalogo dos tipos de aviso do portal para a central "Meu espaco > Notificacoes". Cada tipo se reconhece pelo inicio
 * da {@code dedupeKey} que o gatilho usa. Tres naturezas:
 * <ul>
 *   <li><b>opcional</b>: a pessoa pode desligar no sino; o envio respeita (NotificationService.notifyUsers);</li>
 *   <li><b>essencial</b>: sempre ligado (convite, pedido de vinculo, resposta do suporte, acesso liberado): sem isso a
 *       pessoa perde um passo de que depende;</li>
 *   <li><b>escolhido por squad</b>: horas e entregas, discrepancias; a pessoa escolhe squad a squad no bloco
 *       "Minhas squads" da mesma tela ({@code gerenciadoEm = "minhas-squads"}).</li>
 * </ul>
 */
public final class NotificationCatalog {

    private NotificationCatalog() {}

    public static final String GRUPO_SALAS = "SALAS";
    public static final String GRUPO_PORTAL = "PORTAL";
    public static final String GRUPO_CONTA = "CONTA";
    public static final String GRUPO_SQUAD = "SQUAD";

    /** Âncora do bloco "Minhas squads" na própria tela de Notificações: os avisos por squad são escolhidos lá. */
    public static final String MINHAS_SQUADS = "minhas-squads";

    /**
     * @param gerenciadoEm onde o tipo e escolhido quando nao e uma chave simples: hoje so {@link #MINHAS_SQUADS} (o bloco
     *                     por squad da propria tela). null = a central controla, ou e essencial.
     */
    public record Tipo(String chave, String grupo, String titulo, String descricao, List<String> prefixos, boolean essencial,
                       String gerenciadoEm) {
        public boolean opcional() {
            return !essencial && gerenciadoEm == null;
        }
    }

    public static final List<Tipo> TIPOS = List.of(
            new Tipo("POKER", GRUPO_SALAS, "Lembrete de votação no Poker",
                    "Quando uma sala de Poker assíncrono espera o seu voto.", List.of("POKER_ASYNC:"), false, null),
            new Tipo("RETRO_ACAO", GRUPO_SALAS, "Ação da retrospectiva para mim",
                    "Quando uma ação da retrospectiva é atribuída a você.", List.of("RETRO_ACTION:"), false, null),
            new Tipo("PLANO_TAREFA", GRUPO_SALAS, "Tarefa do plano de ação para mim",
                    "Quando uma tarefa de um plano de ação é atribuída a você.", List.of("PLAN_TASK:"), false, null),
            new Tipo("ANUNCIO", GRUPO_PORTAL, "Avisos do portal",
                    "Comunicados e novidades publicados pela administração.", List.of("ANNOUNCEMENT:"), false, null),
            new Tipo("NOTA_LEMBRETE", GRUPO_PORTAL, "Lembrete das minhas notas",
                    "No dia e na hora que você marcou na nota, em Meu espaço.", List.of("NOTA_LEMBRETE:"), false, null),
            new Tipo("RETROSPECTIVA_ANO", GRUPO_PORTAL, "Meu ano no portal",
                    "Uma vez por ano, em dezembro: o convite para ver os seus números do ano. Vai também para o seu Google Chat, se houver.",
                    List.of(RetrospectivaDoAnoAvisoService.DEDUPE), false, null),

            new Tipo("CONVITE", GRUPO_CONTA, "Convites para squads e salas",
                    "Sempre ligado: é o que leva você até a squad ou sala.", List.of("INVITE:"), true, null),
            new Tipo("VINCULO_PEDIDO", GRUPO_CONTA, "Pedidos de vínculo para aprovar",
                    "Sempre ligado: quem aprova precisa saber que há um pedido esperando.", List.of("LINK_REQUEST_CREATED:"), true, null),
            new Tipo("VINCULO_RESPOSTA", GRUPO_CONTA, "Resposta do meu pedido de vínculo",
                    "Sempre ligado: diz se você entrou na squad.", List.of("LINK_REQUEST_DECIDED:"), true, null),
            new Tipo("SUPORTE", GRUPO_CONTA, "Resposta do suporte",
                    "Sempre ligado: é a resposta ao chamado que você abriu.", List.of("SUPPORT_REPLY:"), true, null),

            new Tipo("HORAS", GRUPO_SQUAD, "Horas no Jira e entregas de dono único",
                    "Só para a liderança. Você escolhe por squad em Minhas squads, logo abaixo.", List.of("JIRA_HOURS", "SPRINT_RISK:"), false,
                    MINHAS_SQUADS),
            new Tipo("DISCREPANCIAS", GRUPO_SQUAD, "Discrepâncias da sprint",
                    "Itens sem estimativa, parados ou sem responsável. Você escolhe por squad em Minhas squads, logo abaixo.",
                    List.of("DISCREPANCIA_PESSOAL:", "DISCREPANCIA_AVISO:"), false, MINHAS_SQUADS),
            new Tipo("ACOES", GRUPO_SQUAD, "Ações da sprint",
                    "Só para a liderança: o que fazer agora na sprint, quando aparece ação nova. A squad liga o aviso em Configurações › Avisos.",
                    List.of(AcoesAvisoService.DEDUPE), false, null),
            new Tipo("ESCOPO", GRUPO_SQUAD, "Sprint que cresceu",
                    "Só para a liderança: quando entram itens depois do início e as horas da sprint sobem 10% ou mais.",
                    List.of(EscopoAvisoService.DEDUPE), false, null));

    public static Optional<Tipo> porChave(String chave) {
        if (chave == null) return Optional.empty();
        return TIPOS.stream().filter(t -> t.chave().equals(chave)).findFirst();
    }

    /** Tipo de uma notificacao, pela chave de deduplicacao do gatilho. Vazio quando nao se reconhece. */
    public static Optional<Tipo> porDedupeKey(String dedupeKey) {
        if (dedupeKey == null || dedupeKey.isBlank()) return Optional.empty();
        for (Tipo t : TIPOS) {
            for (String p : t.prefixos()) if (dedupeKey.startsWith(p)) return Optional.of(t);
        }
        return Optional.empty();
    }
}

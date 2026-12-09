package com.agilespace.backend.dto;

import java.util.List;
import java.util.Map;

/** Contratos da API de pesquisas. */
public final class SurveyDtos {
    private SurveyDtos() {}

    /** Tipos aceitos: scale5, nps, yesno, single, multi, traffic, emoji, text. */
    public record Question(String key, String title, String description, String type, boolean required, List<String> options) {}

    public record SurveyInput(String title, String intro, String subjectKind, String subjectName, String subjectOwner,
                              String identification, Integer minResponses, Integer invitedCount, String closesAt,
                              List<Question> questions, List<String> reportViewerEmails) {}

    /** O que quem responde enxerga. Nunca traz creatorId nem a lista de quem vê o relatório. */
    public record PublicView(String id, String title, String intro, String subjectKind, String subjectName,
                             String subjectOwner, String identification, boolean open, int minResponses,
                             String closesAt, List<Question> questions) {}

    /** Visão de quem cria ou gerencia. */
    public record SurveyView(String id, String creatorId, String title, String intro, String subjectKind,
                             String subjectName, String subjectOwner, String identification, String status,
                             int minResponses, Integer invitedCount, String closesAt, String createdAt, String closedAt,
                             List<Question> questions, List<Viewer> reportViewers, long responseCount) {}

    /** Pessoa autorizada a ver o relatório. */
    public record Viewer(String id, String email, String name) {}

    /** Resposta a uma pergunta: {@code value} (nota, sim/não, escolha única), {@code values} (várias) ou {@code text}. */
    public record Answer(String questionKey, String value, List<String> values, String text) {}

    public record SubmitInput(String token, List<Answer> answers) {}

    public record QuestionReport(String key, String title, String type, int answered, Map<String, Long> distribution,
                                 Double average, Double nps, Double yesShare, List<String> comments) {}

    /** Relatório sempre agregado. {@code hidden} = abaixo do mínimo de respostas: só a contagem aparece. */
    public record Report(String surveyId, String title, String identification, String status, long responses,
                         Integer invitedCount, int minResponses, boolean hidden, Map<String, Long> perDay,
                         List<QuestionReport> questions) {}
}

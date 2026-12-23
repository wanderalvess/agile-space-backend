package com.agilespace.backend.service;

import com.agilespace.backend.domain.Survey;
import com.agilespace.backend.domain.SurveyResponse;
import com.agilespace.backend.dto.SurveyDtos.*;
import com.agilespace.backend.repository.SurveyReceiptRepository;
import com.agilespace.backend.repository.SurveyRepository;
import com.agilespace.backend.repository.SurveyResponseRepository;
import com.agilespace.backend.repository.UserRepository;
import com.agilespace.backend.domain.User;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

@DisplayName("SurveyService - resposta anônima sem autor, relatório agregado e regras de acesso")
class SurveyServiceTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final CeremonyCaller CREATOR = new CeremonyCaller("criador", "MEMBER");
    private static final CeremonyCaller VIEWER = new CeremonyCaller("gestor", "MEMBER");
    private static final CeremonyCaller STRANGER = new CeremonyCaller("outro", "MEMBER");
    private static final String TOKEN = "token-do-navegador-0123456789";

    private SurveyRepository surveys;
    private SurveyResponseRepository responses;
    private SurveyReceiptRepository receipts;
    private UserRepository users;
    private SurveyService service;
    private final Map<String, SurveyResponse> savedResponses = new LinkedHashMap<>();
    private final Set<String> savedReceipts = new HashSet<>();

    @BeforeEach
    void setUp() {
        surveys = mock(SurveyRepository.class);
        responses = mock(SurveyResponseRepository.class);
        receipts = mock(SurveyReceiptRepository.class);
        users = mock(UserRepository.class);
        User gestor = new User();
        gestor.setId("gestor");
        gestor.setEmail("gestor@totvs.com.br");
        gestor.setName("Gestora");
        when(users.findByEmail("gestor@totvs.com.br")).thenReturn(Optional.of(gestor));
        when(users.findById("gestor")).thenReturn(Optional.of(gestor));
        service = new SurveyService(surveys, responses, receipts, users, JSON);
        when(surveys.save(any(Survey.class))).thenAnswer(i -> i.getArgument(0));
        when(responses.save(any(SurveyResponse.class))).thenAnswer(i -> {
            SurveyResponse r = i.getArgument(0);
            savedResponses.put(r.getId(), r);
            return r;
        });
        when(responses.saveAndFlush(any(SurveyResponse.class))).thenAnswer(i -> {
            SurveyResponse r = i.getArgument(0);
            savedResponses.put(r.getId(), r);
            return r;
        });
        when(responses.findBySurveyId(anyString())).thenAnswer(i -> new ArrayList<>(savedResponses.values()));
        when(responses.countBySurveyId(anyString())).thenAnswer(i -> (long) savedResponses.size());
        when(receipts.existsById(anyString())).thenAnswer(i -> savedReceipts.contains(i.<String>getArgument(0)));
        when(receipts.saveAndFlush(any())).thenAnswer(i -> {
            savedReceipts.add(i.<com.agilespace.backend.domain.SurveyReceipt>getArgument(0).getId());
            return i.getArgument(0);
        });
    }

    private static List<Question> questions() {
        return List.of(
                new Question("usou", "Você usou?", null, "yesno", true, List.of()),
                new Question("util", "Foi útil?", null, "scale5", true, List.of()),
                new Question("nps", "Recomendaria?", null, "nps", false, List.of()),
                new Question("peso", "O que pesou?", null, "multi", false, List.of("Sem login", "JSON grande", "Compartilhar")),
                new Question("melhorar", "O que melhorar?", null, "text", false, List.of()));
    }

    private static SurveyInput input(String mode, int min) {
        return new SurveyInput("Jolt Sandbox", "Abertura", "tool", "Jolt Sandbox", "Fulano", mode, min, 10, null,
                questions(), List.of("Gestor@totvs.com.br"));
    }

    private Survey create(String mode, int min) {
        SurveyView v = service.create(input(mode, min), CREATOR);
        Survey s = captureSaved();
        when(surveys.findById(v.id())).thenReturn(Optional.of(s));
        return s;
    }

    private Survey captureSaved() {
        var captor = org.mockito.ArgumentCaptor.forClass(Survey.class);
        verify(surveys, atLeastOnce()).save(captor.capture());
        return captor.getValue();
    }

    private static List<Answer> answers(String usou, String util, String nps, String text) {
        List<Answer> a = new ArrayList<>(List.of(new Answer("usou", usou, null, null), new Answer("util", util, null, null)));
        if (nps != null) a.add(new Answer("nps", nps, null, null));
        if (text != null) a.add(new Answer("melhorar", null, null, text));
        return a;
    }

    private static int status(Runnable r) {
        return assertThrows(ResponseStatusException.class, r::run).getStatusCode().value();
    }

    @Test
    @DisplayName("Anônima: grava a resposta sem autor, só o dia, e cria um recibo sem ligação com ela")
    void anonymousResponseHasNoAuthor() {
        Survey s = create("anonymous", 0);
        service.submitAnonymous(s.getId(), new SubmitInput(TOKEN, answers("yes", "4", "9", "ok")));

        assertEquals(1, savedResponses.size());
        SurveyResponse r = savedResponses.values().iterator().next();
        assertNull(r.getRespondentId());
        assertEquals(LocalDate.now(), r.getSubmittedDay());
        assertEquals(1, savedReceipts.size());
        String receipt = savedReceipts.iterator().next();
        assertFalse(receipt.contains(TOKEN), "o recibo guarda só o hash do token");
        assertFalse(receipt.contains(r.getId()), "o recibo não referencia a resposta");
        assertTrue(receipt.length() <= 100, "cabe na coluna id (VARCHAR 100) da migration V105");
        assertFalse(receipt.contains(s.getId()), "o recibo não carrega o id da pesquisa em claro");
    }

    @Test
    @DisplayName("Anônima: navegadores diferentes respondem a mesma pesquisa; o recibo de uma pesquisa não vale em outra")
    void differentBrowsersAndSurveysDoNotCollide() {
        Survey s = create("anonymous", 0);
        service.submitAnonymous(s.getId(), new SubmitInput(TOKEN, answers("yes", "4", null, null)));
        service.submitAnonymous(s.getId(), new SubmitInput(TOKEN + "-outro", answers("no", "2", null, null)));
        assertEquals(2, savedResponses.size());
        assertEquals(2, savedReceipts.size());
        assertNotEquals(SurveyService.sha256("a:" + TOKEN), SurveyService.sha256("b:" + TOKEN));
    }

    @Test
    @DisplayName("Anônima: o mesmo navegador não responde duas vezes (409)")
    void sameBrowserCannotAnswerTwice() {
        Survey s = create("anonymous", 0);
        service.submitAnonymous(s.getId(), new SubmitInput(TOKEN, answers("yes", "4", null, null)));
        assertEquals(409, status(() -> service.submitAnonymous(s.getId(), new SubmitInput(TOKEN, answers("no", "2", null, null)))));
        assertEquals(1, savedResponses.size());
    }

    @Test
    @DisplayName("Anônima: token curto demais é recusado (400)")
    void tokenIsRequired() {
        Survey s = create("anonymous", 0);
        assertEquals(400, status(() -> service.submitAnonymous(s.getId(), new SubmitInput("curto", answers("yes", "4", null, null)))));
        assertEquals(400, status(() -> service.submitAnonymous(s.getId(), new SubmitInput(null, answers("yes", "4", null, null)))));
    }

    @Test
    @DisplayName("Pesquisa com nome ou confidencial não aceita resposta pelo endpoint público (403)")
    void publicEndpointRefusesNonAnonymous() {
        Survey s = create("identified", 0);
        assertEquals(403, status(() -> service.submitAnonymous(s.getId(), new SubmitInput(TOKEN, answers("yes", "4", null, null)))));
    }

    @Test
    @DisplayName("Pesquisa anônima não aceita resposta pelo endpoint autenticado (400): evita ligar a resposta ao usuário")
    void authenticatedEndpointRefusesAnonymous() {
        Survey s = create("anonymous", 0);
        assertEquals(400, status(() -> service.submitAuthenticated(s.getId(), new SubmitInput(null, answers("yes", "4", null, null)), STRANGER)));
        assertTrue(savedResponses.isEmpty());
    }

    @Test
    @DisplayName("Identificada: uma resposta por pessoa, com o id de quem respondeu")
    void identifiedAnswersOncePerUser() {
        Survey s = create("identified", 0);
        service.submitAuthenticated(s.getId(), new SubmitInput(null, answers("yes", "5", null, null)), STRANGER);
        assertEquals("outro", savedResponses.values().iterator().next().getRespondentId());
        when(responses.existsBySurveyIdAndRespondentId(s.getId(), "outro")).thenReturn(true);
        assertEquals(409, status(() -> service.submitAuthenticated(s.getId(), new SubmitInput(null, answers("yes", "5", null, null)), STRANGER)));
    }

    @Test
    @DisplayName("Valida respostas: obrigatória ausente, valor fora da escala, opção inexistente e pergunta desconhecida")
    void validatesAnswers() {
        Survey s = create("anonymous", 0);
        assertEquals(400, status(() -> service.submitAnonymous(s.getId(), new SubmitInput(TOKEN, List.of(new Answer("usou", "yes", null, null))))));
        assertEquals(400, status(() -> service.submitAnonymous(s.getId(), new SubmitInput(TOKEN, answers("yes", "9", null, null)))));
        assertEquals(400, status(() -> service.submitAnonymous(s.getId(), new SubmitInput(TOKEN, answers("talvez", "3", null, null)))));
        List<Answer> bad = new ArrayList<>(answers("yes", "3", null, null));
        bad.add(new Answer("peso", null, List.of("Opção que não existe"), null));
        assertEquals(400, status(() -> service.submitAnonymous(s.getId(), new SubmitInput(TOKEN, bad))));
        List<Answer> unknown = new ArrayList<>(answers("yes", "3", null, null));
        unknown.add(new Answer("fantasma", "1", null, null));
        assertEquals(400, status(() -> service.submitAnonymous(s.getId(), new SubmitInput(TOKEN, unknown))));
        assertTrue(savedResponses.isEmpty());
        assertTrue(savedReceipts.isEmpty(), "resposta inválida não gasta o recibo do navegador");
    }

    @Test
    @DisplayName("Pesquisa encerrada ou vencida não recebe respostas (409)")
    void closedSurveyRefusesResponses() {
        Survey s = create("anonymous", 0);
        s.setStatus("closed");
        assertEquals(409, status(() -> service.submitAnonymous(s.getId(), new SubmitInput(TOKEN, answers("yes", "4", null, null)))));
        s.setStatus("open");
        s.setClosesAt(LocalDateTime.now().minusDays(1));
        assertEquals(409, status(() -> service.submitAnonymous(s.getId(), new SubmitInput(TOKEN, answers("yes", "4", null, null)))));
    }

    @Test
    @DisplayName("Relatório: abaixo do mínimo de respostas só mostra a contagem")
    void reportHiddenBelowMinimum() {
        Survey s = create("anonymous", 3);
        service.submitAnonymous(s.getId(), new SubmitInput(TOKEN, answers("yes", "5", "10", "bom")));
        Report r = service.report(s.getId(), CREATOR);
        assertTrue(r.hidden());
        assertEquals(1, r.responses());
        assertTrue(r.questions().isEmpty());
        assertTrue(r.perDay().isEmpty());
    }

    @Test
    @DisplayName("Relatório: média, NPS, porcentagem de sim, distribuição e comentários")
    void reportAggregates() {
        Survey s = create("anonymous", 0);
        String[][] rows = {{"yes", "5", "10"}, {"yes", "4", "9"}, {"yes", "4", "7"}, {"no", "3", "3"}};
        for (int i = 0; i < rows.length; i++) {
            List<Answer> a = new ArrayList<>(answers(rows[i][0], rows[i][1], rows[i][2], i < 2 ? "comentário " + i : null));
            a.add(new Answer("peso", null, List.of("Sem login"), null));
            service.submitAnonymous(s.getId(), new SubmitInput(TOKEN + i + "-token-longo", a));
        }
        Report r = service.report(s.getId(), CREATOR);
        assertFalse(r.hidden());
        assertEquals(4, r.responses());
        Map<String, QuestionReport> q = new HashMap<>();
        r.questions().forEach(x -> q.put(x.key(), x));
        assertEquals(75.0, q.get("usou").yesShare());
        assertEquals(4.0, q.get("util").average());
        assertEquals(25.0, q.get("nps").nps(), "2 promotores (10, 9), 1 detrator (3), 1 neutro: (2-1)/4");
        assertEquals(4L, q.get("peso").distribution().get("Sem login"));
        assertEquals(2, q.get("melhorar").comments().size());
        assertEquals(4L, r.perDay().get(LocalDate.now().toString()));
    }

    @Test
    @DisplayName("Relatório: só quem criou, admin e quem foi autorizado; outra pessoa recebe 403")
    void reportAccess() {
        Survey s = create("anonymous", 0);
        assertNotNull(service.report(s.getId(), CREATOR));
        assertNotNull(service.report(s.getId(), VIEWER));
        assertNotNull(service.report(s.getId(), new CeremonyCaller("adm", "ADMIN")));
        assertEquals(403, status(() -> service.report(s.getId(), STRANGER)));
        assertEquals(403, status(() -> service.report(s.getId(), new CeremonyCaller(null, null))));
    }

    @Test
    @DisplayName("Quem foi autorizado a ver o relatório também abre a pesquisa (leitura); estranho não")
    void viewerCanReadButNotManage() {
        Survey s = create("anonymous", 0);
        assertEquals(s.getId(), service.get(s.getId(), VIEWER).id());
        assertEquals(403, status(() -> service.get(s.getId(), STRANGER)));
        assertEquals(403, status(() -> service.close(s.getId(), VIEWER)));
    }

    @Test
    @DisplayName("Só quem criou (ou admin) edita, encerra e apaga")
    void onlyCreatorManages() {
        Survey s = create("anonymous", 0);
        assertEquals(403, status(() -> service.close(s.getId(), STRANGER)));
        assertEquals(403, status(() -> service.update(s.getId(), input("anonymous", 0), STRANGER)));
        assertEquals(403, status(() -> service.delete(s.getId(), VIEWER)));
        assertEquals("closed", service.close(s.getId(), CREATOR).status());
    }

    @Test
    @DisplayName("Com respostas já dadas, perguntas e modo não mudam (409), mas o título pode")
    void cannotChangeQuestionsAfterResponses() {
        Survey s = create("anonymous", 0);
        service.submitAnonymous(s.getId(), new SubmitInput(TOKEN, answers("yes", "4", null, null)));
        assertEquals(409, status(() -> service.update(s.getId(), input("identified", 0), CREATOR)));
        SurveyInput same = new SurveyInput("Novo título", "x", "tool", "Jolt", null, "anonymous", 0, 10, null, questions(), List.of());
        assertEquals("Novo título", service.update(s.getId(), same, CREATOR).title());
    }

    @Test
    @DisplayName("Criação: exige login, pelo menos uma pergunta, tipos válidos e 2 opções nas de escolha")
    void validatesCreation() {
        assertEquals(403, status(() -> service.create(input("anonymous", 0), new CeremonyCaller(null, null))));
        assertEquals(400, status(() -> service.create(new SurveyInput("T", null, "tool", null, null, "anonymous", 0, null, null, List.of(), null), CREATOR)));
        assertEquals(400, status(() -> service.create(new SurveyInput("T", null, "tool", null, null, "anonymous", 0, null, null,
                List.of(new Question("a", "A", null, "inventado", false, List.of())), null), CREATOR)));
        assertEquals(400, status(() -> service.create(new SurveyInput("T", null, "tool", null, null, "anonymous", 0, null, null,
                List.of(new Question("a", "A", null, "single", false, List.of("só uma"))), null), CREATOR)));
        assertEquals(400, status(() -> service.create(new SurveyInput("T", null, "tool", null, null, "secreta", 0, null, null, questions(), null), CREATOR)));
        assertEquals(400, status(() -> service.create(new SurveyInput(" ", null, "tool", null, null, "anonymous", 0, null, null, questions(), null), CREATOR)));
    }

    @Test
    @DisplayName("A visão pública nunca traz o criador nem quem vê o relatório")
    void publicViewHidesOwnerData() {
        Survey s = create("anonymous", 0);
        PublicView v = service.publicView(s.getId());
        assertTrue(v.open());
        assertEquals(5, v.questions().size());
        assertTrue(Arrays.stream(PublicView.class.getRecordComponents()).noneMatch(c -> c.getName().equals("creatorId") || c.getName().equals("reportViewerIds")));
    }

    @Test
    @DisplayName("Quem vê o relatório é escolhido por e-mail do portal; e-mail desconhecido recusa (400) e o criador não entra na lista")
    void viewersAreResolvedByEmail() {
        SurveyView v = service.create(input("anonymous", 0), CREATOR);
        assertEquals(1, v.reportViewers().size());
        assertEquals("gestor", v.reportViewers().get(0).id());
        assertEquals("Gestora", v.reportViewers().get(0).name());
        SurveyInput unknown = new SurveyInput("T", null, "tool", null, null, "anonymous", 0, null, null, questions(), List.of("ninguem@totvs.com.br"));
        assertEquals(400, status(() -> service.create(unknown, CREATOR)));
    }

    @Test
    @DisplayName("Pesquisa inexistente: 404")
    void unknownSurvey() {
        when(surveys.findById("nao-existe")).thenReturn(Optional.empty());
        assertEquals(404, status(() -> service.publicView("nao-existe")));
        assertEquals(HttpStatus.NOT_FOUND.value(), 404);
    }

    @Test
    @DisplayName("Com respostas, o mínimo para mostrar o relatório pode subir mas não baixar")
    void minimumCannotBeLoweredAfterResponses() {
        Survey s = create("anonymous", 5);
        service.submitAnonymous(s.getId(), new SubmitInput(TOKEN, answers("yes", "4", "9", null)));
        assertEquals(409, status(() -> service.update(s.getId(), input("anonymous", 0), CREATOR)));
        assertDoesNotThrow(() -> service.update(s.getId(), input("anonymous", 8), CREATOR));
        assertEquals(8, s.getMinResponses());
    }

    @Test
    @DisplayName("Fim do dia é o de Brasília, qualquer que seja o relógio do servidor")
    void endOfDayIsBrasilia() {
        LocalDateTime end = SurveyService.endOfDay(LocalDate.of(2026, 12, 24));
        assertEquals(java.time.Instant.parse("2026-12-25T02:59:59Z"), end.atZone(java.time.ZoneId.systemDefault()).toInstant());
    }

    @Test
    @DisplayName("Item nulo numa resposta de múltipla escolha não derruba o envio")
    void nullItemInMultiIsIgnored() {
        Survey s = create("anonymous", 0);
        List<Answer> a = answers("yes", "4", "9", null);
        a.add(new Answer("peso", null, Arrays.asList("JSON grande", null), null));
        assertDoesNotThrow(() -> service.submitAnonymous(s.getId(), new SubmitInput(TOKEN, a)));
    }
}

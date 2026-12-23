package com.agilespace.backend.service;

import com.agilespace.backend.domain.Survey;
import com.agilespace.backend.domain.SurveyReceipt;
import com.agilespace.backend.domain.SurveyResponse;
import com.agilespace.backend.dto.SurveyDtos.*;
import com.agilespace.backend.repository.SurveyReceiptRepository;
import com.agilespace.backend.repository.SurveyRepository;
import com.agilespace.backend.repository.SurveyResponseRepository;
import com.agilespace.backend.repository.UserRepository;
import com.agilespace.backend.domain.User;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.*;

/**
 * Pesquisas e feedbacks. Regras principais:
 * <ul>
 *   <li>Pesquisa anônima: responde-se sem login; o servidor não recebe nem grava quem respondeu. A trava contra voto
 *       duplicado é um recibo (pesquisa + hash do token do navegador) sem ligação com a resposta e sem horário.</li>
 *   <li>Confidencial/identificada: exigem login; uma resposta por pessoa.</li>
 *   <li>O relatório é sempre agregado e some abaixo do mínimo de respostas (anonimato com poucas respostas é ilusão).</li>
 * </ul>
 */
@Service
@RequiredArgsConstructor
public class SurveyService {

    private static final java.time.ZoneId ZONE = java.time.ZoneId.of("America/Sao_Paulo");
    public static final int MAX_QUESTIONS = 30;
    public static final int MAX_OPTIONS = 12;
    public static final int MAX_TITLE = 255;
    public static final int MAX_LONG_TEXT = 2000;
    public static final int MAX_OPTION = 120;
    public static final int MAX_RESPONSES = 5000;
    static final Set<String> TYPES = Set.of("scale5", "nps", "yesno", "single", "multi", "traffic", "emoji", "text");
    static final Set<String> KINDS = Set.of("tool", "work", "squad", "free");
    static final Set<String> MODES = Set.of("anonymous", "confidential", "identified");

    private final SurveyRepository surveys;
    private final SurveyResponseRepository responses;
    private final SurveyReceiptRepository receipts;
    private final UserRepository users;
    private final ObjectMapper mapper;

    private static ResponseStatusException bad(String m) { return new ResponseStatusException(HttpStatus.BAD_REQUEST, m); }
    private static ResponseStatusException forbidden(String m) { return new ResponseStatusException(HttpStatus.FORBIDDEN, m); }
    private static ResponseStatusException notFound() { return new ResponseStatusException(HttpStatus.NOT_FOUND, "Pesquisa não encontrada."); }
    private static ResponseStatusException conflict(String m) { return new ResponseStatusException(HttpStatus.CONFLICT, m); }

    // ---------- Criação e edição ----------

    @Transactional
    public SurveyView create(SurveyInput in, CeremonyCaller caller) {
        requireAuthenticated(caller);
        Survey s = Survey.builder().id(UUID.randomUUID().toString()).creatorId(caller.id()).status("open")
                .createdAt(LocalDateTime.now()).build();
        apply(s, in);
        return view(surveys.save(s));
    }

    @Transactional
    public SurveyView update(String id, SurveyInput in, CeremonyCaller caller) {
        Survey s = require(id);
        requireManager(s, caller);
        if (in != null && responses.countBySurveyId(id) > 0) {
            // Mudar perguntas ou o modo com respostas já dadas invalida o que as pessoas viram ao responder.
            // Compara ANTES de aplicar, para não deixar a entidade pela metade.
            JsonNode newQuestions = mapper.valueToTree(cleanQuestions(in.questions()));
            String newMode = in.identification() == null ? "anonymous" : in.identification();
            if (!s.getQuestions().equals(newQuestions) || !s.getIdentification().equals(newMode)) {
                throw conflict("Já há respostas: não dá mais para mudar perguntas nem o modo de identificação.");
            }
            // Quem respondeu leu "o relatório só aparece com pelo menos N respostas": baixar o N depois quebraria a promessa.
            int newMin = in.minResponses() == null ? 5 : in.minResponses();
            if (newMin < s.getMinResponses()) {
                throw conflict("Já há respostas: o mínimo de respostas pode subir, mas não pode baixar.");
            }
        }
        apply(s, in);
        return view(surveys.save(s));
    }

    @Transactional
    public SurveyView close(String id, CeremonyCaller caller) {
        Survey s = require(id);
        requireManager(s, caller);
        if (!"closed".equals(s.getStatus())) {
            s.setStatus("closed");
            s.setClosedAt(LocalDateTime.now());
            surveys.save(s);
        }
        return view(s);
    }

    @Transactional
    public void delete(String id, CeremonyCaller caller) {
        Survey s = require(id);
        requireManager(s, caller);
        surveys.delete(s);
    }

    @Transactional(readOnly = true)
    public List<SurveyView> listMine(CeremonyCaller caller) {
        requireAuthenticated(caller);
        return surveys.findByCreatorIdOrderByCreatedAtDesc(caller.id()).stream().map(this::view).toList();
    }

    @Transactional(readOnly = true)
    public SurveyView get(String id, CeremonyCaller caller) {
        Survey s = require(id);
        requireReportViewer(s, caller);
        return view(s);
    }

    // ---------- Quem responde ----------

    @Transactional(readOnly = true)
    public PublicView publicView(String id) {
        Survey s = require(id);
        return new PublicView(s.getId(), s.getTitle(), s.getIntro(), s.getSubjectKind(), s.getSubjectName(),
                s.getSubjectOwner(), s.getIdentification(), isOpen(s), s.getMinResponses(),
                s.getClosesAt() == null ? null : s.getClosesAt().toString(), questions(s));
    }

    /** Pesquisa anônima, sem login. {@code token} é gerado e guardado só no navegador de quem responde. */
    @Transactional
    public void submitAnonymous(String id, SubmitInput in) {
        Survey s = require(id);
        if (!"anonymous".equals(s.getIdentification())) {
            throw forbidden("Esta pesquisa exige login para responder.");
        }
        if (in == null || in.token() == null || in.token().length() < 16 || in.token().length() > 128) {
            throw bad("Não foi possível validar este navegador. Recarregue a página e tente de novo.");
        }
        ensureAcceptingResponses(s);
        JsonNode answers = validAnswers(s, in.answers());
        // 64 caracteres (SHA-256 em hex): o id da pesquisa já entra no hash, e a coluna id tem 100 (o par id:hash tinha 101).
        String receiptId = sha256(s.getId() + ":" + in.token());
        if (receipts.existsById(receiptId)) {
            throw conflict("Este navegador já respondeu esta pesquisa.");
        }
        try {
            receipts.saveAndFlush(SurveyReceipt.builder().id(receiptId).surveyId(s.getId()).build());
        } catch (DataIntegrityViolationException e) {
            throw conflict("Este navegador já respondeu esta pesquisa.");
        }
        responses.save(SurveyResponse.builder().id(UUID.randomUUID().toString()).surveyId(s.getId())
                .respondentId(null).submittedDay(LocalDate.now(ZONE)).answers(answers).build());
    }

    /** Pesquisa confidencial ou identificada: exige login, uma resposta por pessoa. */
    @Transactional
    public void submitAuthenticated(String id, SubmitInput in, CeremonyCaller caller) {
        requireAuthenticated(caller);
        Survey s = require(id);
        if ("anonymous".equals(s.getIdentification())) {
            throw bad("Esta pesquisa é anônima: responda pelo link público.");
        }
        ensureAcceptingResponses(s);
        JsonNode answers = validAnswers(s, in == null ? null : in.answers());
        if (responses.existsBySurveyIdAndRespondentId(s.getId(), caller.id())) {
            throw conflict("Você já respondeu esta pesquisa.");
        }
        try {
            responses.saveAndFlush(SurveyResponse.builder().id(UUID.randomUUID().toString()).surveyId(s.getId())
                    .respondentId(caller.id()).submittedDay(LocalDate.now(ZONE)).answers(answers).build());
        } catch (DataIntegrityViolationException e) {
            throw conflict("Você já respondeu esta pesquisa.");
        }
    }

    // ---------- Relatório ----------

    @Transactional(readOnly = true)
    public Report report(String id, CeremonyCaller caller) {
        Survey s = require(id);
        requireReportViewer(s, caller);
        List<SurveyResponse> all = responses.findBySurveyId(id);
        boolean hidden = all.size() < s.getMinResponses();
        Map<String, Long> perDay = new TreeMap<>();
        if (!hidden) {
            for (SurveyResponse r : all) {
                perDay.merge(r.getSubmittedDay().toString(), 1L, Long::sum);
            }
        }
        List<QuestionReport> qs = new ArrayList<>();
        if (!hidden) {
            for (Question q : questions(s)) {
                qs.add(questionReport(s, q, all));
            }
        }
        return new Report(s.getId(), s.getTitle(), s.getIdentification(), s.getStatus(), all.size(), s.getInvitedCount(),
                s.getMinResponses(), hidden, perDay, qs);
    }

    private QuestionReport questionReport(Survey s, Question q, List<SurveyResponse> all) {
        Map<String, Long> dist = new LinkedHashMap<>();
        List<String> comments = new ArrayList<>();
        int answered = 0;
        double sum = 0;
        int numeric = 0;
        for (SurveyResponse r : all) {
            for (JsonNode a : r.getAnswers()) {
                if (!q.key().equals(a.path("questionKey").asText())) continue;
                if ("text".equals(q.type())) {
                    String t = a.path("text").asText("").strip();
                    if (!t.isEmpty()) { comments.add(t); answered++; }
                } else if ("multi".equals(q.type())) {
                    JsonNode vs = a.path("values");
                    if (vs.isArray() && vs.size() > 0) {
                        answered++;
                        vs.forEach(v -> dist.merge(v.asText(), 1L, Long::sum));
                    }
                } else {
                    String v = a.path("value").asText("");
                    if (!v.isEmpty()) {
                        answered++;
                        dist.merge(v, 1L, Long::sum);
                        if ("scale5".equals(q.type()) || "nps".equals(q.type())) {
                            sum += Double.parseDouble(v);
                            numeric++;
                        }
                    }
                }
            }
        }
        Double average = "scale5".equals(q.type()) && numeric > 0 ? round1(sum / numeric) : null;
        Double nps = null;
        if ("nps".equals(q.type()) && numeric > 0) {
            long promoters = 0, detractors = 0;
            for (Map.Entry<String, Long> e : dist.entrySet()) {
                int n = Integer.parseInt(e.getKey());
                if (n >= 9) promoters += e.getValue(); else if (n <= 6) detractors += e.getValue();
            }
            nps = round1(100.0 * (promoters - detractors) / numeric);
        }
        Double yes = "yesno".equals(q.type()) && answered > 0 ? round1(100.0 * dist.getOrDefault("yes", 0L) / answered) : null;
        // Comentários em ordem embaralhada de forma estável: a ordem de chegada não vira pista de quem escreveu.
        // Ordena antes: embaralhar a lista na ordem de chegada com semente conhecida se desfaz.
        Collections.sort(comments);
        Collections.shuffle(comments, new Random(s.getId().hashCode()));
        return new QuestionReport(q.key(), q.title(), q.type(), answered, dist, average, nps, yes, comments);
    }

    private static double round1(double v) { return Math.round(v * 10.0) / 10.0; }

    // ---------- Validação ----------

    private void apply(Survey s, SurveyInput in) {
        if (in == null) throw bad("Corpo da requisição vazio.");
        s.setTitle(text(in.title(), MAX_TITLE, "O título", true));
        s.setIntro(text(in.intro(), MAX_LONG_TEXT, "O texto de abertura", false));
        String kind = in.subjectKind() == null ? "free" : in.subjectKind();
        if (!KINDS.contains(kind)) throw bad("Assunto inválido.");
        s.setSubjectKind(kind);
        s.setSubjectName(text(in.subjectName(), MAX_TITLE, "O nome do assunto", false));
        s.setSubjectOwner(text(in.subjectOwner(), MAX_TITLE, "O criador", false));
        String mode = in.identification() == null ? "anonymous" : in.identification();
        if (!MODES.contains(mode)) throw bad("Modo de identificação inválido.");
        s.setIdentification(mode);
        int min = in.minResponses() == null ? 5 : in.minResponses();
        if (min < 0 || min > 1000) throw bad("O mínimo de respostas deve ficar entre 0 e 1000.");
        s.setMinResponses(min);
        if (in.invitedCount() != null && (in.invitedCount() < 1 || in.invitedCount() > 100000)) {
            throw bad("O número de convidados é inválido.");
        }
        s.setInvitedCount(in.invitedCount());
        s.setClosesAt(parseDate(in.closesAt()));
        s.setQuestions(mapper.valueToTree(cleanQuestions(in.questions())));
        List<String> viewers = resolveViewers(in.reportViewerEmails(), s.getCreatorId());
        s.setReportViewerIds(mapper.valueToTree(viewers));
    }

    /** Converte e-mails do portal em ids. E-mail que não é de ninguém do portal recusa a pesquisa (400), listando quais. */
    private List<String> resolveViewers(List<String> emails, String creatorId) {
        if (emails == null || emails.isEmpty()) return List.of();
        Set<String> ids = new LinkedHashSet<>();
        List<String> unknown = new ArrayList<>();
        for (String raw : emails.stream().filter(e -> e != null && !e.isBlank()).map(e -> e.strip().toLowerCase()).distinct().limit(50).toList()) {
            Optional<User> user = users.findByEmail(raw);
            if (user.isPresent()) {
                if (!user.get().getId().equals(creatorId)) ids.add(user.get().getId());
            } else {
                unknown.add(raw);
            }
        }
        if (!unknown.isEmpty()) throw bad("Não encontrei no portal: " + String.join(", ", unknown) + ".");
        return new ArrayList<>(ids);
    }

    private static LocalDateTime parseDate(String v) {
        if (v == null || v.isBlank()) return null;
        try {
            return v.length() <= 10 ? endOfDay(LocalDate.parse(v)) : LocalDateTime.parse(v);
        } catch (DateTimeParseException e) {
            throw bad("A data de encerramento é inválida.");
        }
    }

    /** Fim do dia em Brasília, no relógio do servidor (UTC em produção): "até dia 24" fechava às 21h. */
    static LocalDateTime endOfDay(LocalDate day) {
        return ServerTime.toLocal(day.atTime(23, 59, 59).atZone(ZONE).toInstant());
    }

    private static String text(String v, int max, String label, boolean required) {
        String t = v == null ? "" : v.strip();
        if (t.isEmpty()) {
            if (required) throw bad(label + " é obrigatório.");
            return null;
        }
        if (t.length() > max) throw bad(label + " excede " + max + " caracteres.");
        return t;
    }

    List<Question> cleanQuestions(List<Question> in) {
        if (in == null || in.isEmpty()) throw bad("Adicione pelo menos uma pergunta.");
        if (in.size() > MAX_QUESTIONS) throw bad("No máximo " + MAX_QUESTIONS + " perguntas.");
        List<Question> out = new ArrayList<>();
        Set<String> keys = new HashSet<>();
        for (Question q : in) {
            if (q == null) throw bad("Pergunta inválida.");
            String key = text(q.key(), 100, "A chave da pergunta", true);
            if (!keys.add(key)) throw bad("Há perguntas com a mesma chave.");
            String title = text(q.title(), MAX_TITLE, "O texto da pergunta", true);
            String type = q.type() == null ? "" : q.type();
            if (!TYPES.contains(type)) throw bad("Tipo de pergunta inválido.");
            List<String> options = List.of();
            if ("single".equals(type) || "multi".equals(type)) {
                options = q.options() == null ? List.of() : q.options().stream()
                        .filter(o -> o != null && !o.isBlank()).map(String::strip).toList();
                if (options.size() < 2) throw bad("A pergunta \"" + title + "\" precisa de pelo menos 2 opções.");
                if (options.size() > MAX_OPTIONS) throw bad("No máximo " + MAX_OPTIONS + " opções por pergunta.");
                if (options.stream().anyMatch(o -> o.length() > MAX_OPTION) || new HashSet<>(options).size() != options.size()) {
                    throw bad("As opções precisam ser diferentes e ter até " + MAX_OPTION + " caracteres.");
                }
            }
            out.add(new Question(key, title, text(q.description(), MAX_LONG_TEXT, "A descrição", false), type, q.required(), options));
        }
        return out;
    }

    private JsonNode validAnswers(Survey s, List<Answer> in) {
        List<Question> qs = questions(s);
        Map<String, Answer> byKey = new HashMap<>();
        if (in != null) {
            for (Answer a : in) {
                if (a == null || a.questionKey() == null || byKey.put(a.questionKey(), a) != null) {
                    throw bad("Respostas inválidas.");
                }
            }
        }
        for (String k : byKey.keySet()) {
            if (qs.stream().noneMatch(q -> q.key().equals(k))) throw bad("Há resposta para uma pergunta que não existe.");
        }
        List<Answer> clean = new ArrayList<>();
        for (Question q : qs) {
            Answer a = byKey.get(q.key());
            boolean empty = a == null || ((a.value() == null || a.value().isBlank())
                    && (a.values() == null || a.values().isEmpty()) && (a.text() == null || a.text().isBlank()));
            if (empty) {
                if (q.required()) throw bad("Responda: " + q.title());
                continue;
            }
            clean.add(checkAnswer(q, a));
        }
        if (clean.isEmpty()) throw bad("Responda pelo menos uma pergunta.");
        return mapper.valueToTree(clean);
    }

    private Answer checkAnswer(Question q, Answer a) {
        switch (q.type()) {
            case "scale5": return value(q, a, Set.of("1", "2", "3", "4", "5"));
            case "nps": return value(q, a, Set.of("0", "1", "2", "3", "4", "5", "6", "7", "8", "9", "10"));
            case "yesno": return value(q, a, Set.of("yes", "no"));
            case "traffic": return value(q, a, Set.of("green", "yellow", "red"));
            case "emoji": return value(q, a, Set.of("happy", "neutral", "sad"));
            case "single": return value(q, a, new HashSet<>(q.options()));
            case "multi": {
                List<String> vs = a.values() == null ? List.of() : a.values().stream().filter(Objects::nonNull).map(String::strip).distinct().toList();
                if (vs.isEmpty() || !new HashSet<>(q.options()).containsAll(vs)) throw bad("Opção inválida em: " + q.title());
                return new Answer(q.key(), null, vs, null);
            }
            default: {
                String t = text(a.text(), MAX_LONG_TEXT, "O comentário", false);
                if (t == null) throw bad("Responda: " + q.title());
                return new Answer(q.key(), null, null, t);
            }
        }
    }

    private static Answer value(Question q, Answer a, Set<String> valid) {
        String v = a.value() == null ? "" : a.value().strip();
        if (!valid.contains(v)) throw bad("Valor inválido em: " + q.title());
        return new Answer(q.key(), v, null, null);
    }

    // ---------- Acesso ----------

    private Survey require(String id) {
        return surveys.findById(id).orElseThrow(SurveyService::notFound);
    }

    private static void requireAuthenticated(CeremonyCaller caller) {
        if (caller == null || !caller.isAuthenticated()) throw forbidden("Faça login para continuar.");
    }

    private static void requireManager(Survey s, CeremonyCaller caller) {
        requireAuthenticated(caller);
        if (!(caller.isAdmin() || caller.is(s.getCreatorId()))) throw forbidden("Apenas quem criou a pesquisa pode alterá-la.");
    }

    private void requireReportViewer(Survey s, CeremonyCaller caller) {
        requireAuthenticated(caller);
        if (caller.isAdmin() || caller.is(s.getCreatorId())) return;
        for (JsonNode v : s.getReportViewerIds()) {
            if (caller.is(v.asText())) return;
        }
        throw forbidden("Você não tem acesso ao relatório desta pesquisa.");
    }

    private void ensureAcceptingResponses(Survey s) {
        if (!isOpen(s)) throw conflict("Esta pesquisa já foi encerrada.");
        if (responses.countBySurveyId(s.getId()) >= MAX_RESPONSES) throw conflict("Esta pesquisa atingiu o limite de respostas.");
    }

    private static boolean isOpen(Survey s) {
        return "open".equals(s.getStatus()) && (s.getClosesAt() == null || s.getClosesAt().isAfter(LocalDateTime.now()));
    }

    private List<Question> questions(Survey s) {
        return mapper.convertValue(s.getQuestions(), new TypeReference<List<Question>>() {});
    }

    private SurveyView view(Survey s) {
        List<String> viewerIds = mapper.convertValue(s.getReportViewerIds(), new TypeReference<List<String>>() {});
        List<Viewer> viewers = viewerIds.stream().map(id -> users.findById(id)
                .map(u -> new Viewer(u.getId(), u.getEmail(), u.getName())).orElse(new Viewer(id, null, null))).toList();
        return new SurveyView(s.getId(), s.getCreatorId(), s.getTitle(), s.getIntro(), s.getSubjectKind(), s.getSubjectName(),
                s.getSubjectOwner(), s.getIdentification(), s.getStatus(), s.getMinResponses(), s.getInvitedCount(),
                s.getClosesAt() == null ? null : s.getClosesAt().toString(), s.getCreatedAt().toString(),
                s.getClosedAt() == null ? null : s.getClosedAt().toString(), questions(s), viewers,
                responses.countBySurveyId(s.getId()));
    }

    static String sha256(String v) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(v.getBytes(StandardCharsets.UTF_8));
            StringBuilder b = new StringBuilder();
            for (byte x : d) b.append(String.format("%02x", x));
            return b.toString();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}

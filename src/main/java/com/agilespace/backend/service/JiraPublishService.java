package com.agilespace.backend.service;

import com.agilespace.backend.domain.*;
import com.agilespace.backend.dto.JiraPublishDtos;
import com.agilespace.backend.repository.*;
import com.agilespace.backend.websocket.PokerWebSocketHandler;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Publica no Jira o resultado do refinamento de uma tarefa do Poker: renomeia a pai com a estimativa
 * "(DEV 10h / QA 12h)", cria as sub-tarefas configuradas pela squad com as horas de cada papel e comenta
 * em cada sub-tarefa o que foi combinado (notas DEV e QA). Tudo vira um {@link JiraPublishJob} com passos
 * ordenados: um passo concluído nunca é refeito, então a retentativa só continua de onde parou.
 *
 * <p>Guard rails: só existem três tipos de passo (os três métodos de escrita do {@link JiraService}); o tipo
 * de sub-tarefa precisa estar entre os configurados pela squad; comentários só em sub-tarefas criadas pelo
 * próprio job; antes de criar, confere no Jira se a sub com o mesmo título e tipo já existe sob a pai.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class JiraPublishService {

    public static final String WS_EVENT = "JIRA_PUBLISH_UPDATED";
    /** Sufixo que o time já põe no título da pai: "(DEV 10h / QA 12h)", "(DEV 8h)", "(QA 4h)". */
    static final Pattern ESTIMATE_SUFFIX = Pattern.compile("\\s*\\((?:DEV\\s*[0-9.,]+h?(?:\\s*/\\s*(?:QA\\s*[0-9.,]+h?)?)?|QA\\s*[0-9.,]+h?)\\)\\s*$", Pattern.CASE_INSENSITIVE);
    private static final Set<String> KINDS = Set.of(JiraPublishStep.RENAME_PARENT, JiraPublishStep.CREATE_SUBTASK, JiraPublishStep.ADD_COMMENT);
    private static final int MAX_STEPS = 60;
    private static final int MAX_COMMENT_LENGTH = 30_000;
    private static final int MAX_QUEUE_JOBS = 200;
    private static final int MAX_EVENTS = 500;
    /** Sem sinal de vida por tanto tempo, um envio "em andamento" é tratado como travado (dá para retomar ou descartar). */
    static final long STALE_MINUTES = 10;

    private final JiraPublishJobRepository jobRepository;
    private final JiraPublishStepRepository stepRepository;
    private final JiraPublishEventRepository eventRepository;
    private final UserRepository userRepository;
    private final SquadAccessService squadAccessService;
    private final SquadSubtaskTemplateRepository templateRepository;
    private final PokerRoomRepository roomRepository;
    private final PokerParticipantRepository participantRepository;
    private final SquadRepository squadRepository;
    private final UserJiraConfigRepository userJiraConfigRepository;
    private final JiraService jiraService;
    private final PokerWebSocketHandler webSocketHandler;
    private final ObjectMapper objectMapper;

    /** Mesma política do PokerService. Montagem manual: legacy (LEAD concede, como antes). */
    private com.agilespace.backend.security.LeadPolicy leadPolicy = com.agilespace.backend.security.LeadPolicy.LEGACY;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setLeadPolicy(com.agilespace.backend.security.LeadPolicy leadPolicy) {
        if (leadPolicy != null) this.leadPolicy = leadPolicy;
    }

    record Creds(String domain, String token) {}

    // ------------------------------------------------------------------ prévia

    public JiraPublishDtos.Preview preview(String roomId, String issueId, String callerId, String callerRole) {
        PokerRoom room = requireRoom(roomId);
        requireRoomParticipant(room, callerId, callerRole);
        JsonNode issue = requireIssue(room, issueId);

        String parentKey = text(issue, "key");
        if (parentKey == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Esta tarefa não tem chave do Jira (não foi importada).");
        }
        parentKey = JiraService.assertIssueKey(parentKey);
        String squadId = room.getTeam();
        if (isBlank(squadId)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A sala não está ligada a uma squad; não dá para saber quais sub-tarefas criar.");
        }
        String parentType = text(issue, "jiraType");
        List<SquadSubtaskTemplate> templates = templatesFor(squadId, parentType);

        boolean hoursDeck = "hours".equalsIgnoreCase(room.getDeckType());
        Double devHours = hoursDeck ? parseHours(roleValue(issue, "dev")) : null;
        Double qaHours = hoursDeck ? parseHours(roleValue(issue, "qa")) : null;
        List<String> warnings = new ArrayList<>();
        if (templates.isEmpty()) {
            warnings.add("Nenhuma sub-tarefa configurada para a squad " + squadId
                    + (parentType != null ? " com issue pai do tipo \"" + parentType + "\"" : "")
                    + ": o envio só renomeia a pai (e comenta nela, se você escrever um comentário). Configure em Sub-tarefas do time.");
        }
        if (!hoursDeck) warnings.add("A sala não usa o baralho de horas: as sub-tarefas vão sem estimativa.");
        if (hoursDeck && devHours == null) warnings.add("Sem estimativa DEV para esta tarefa.");
        if (hoursDeck && qaHours == null) warnings.add("Sem estimativa QA para esta tarefa.");

        String currentSummary = text(issue, "title");
        String baseSummary = stripEstimateSuffix(currentSummary == null ? parentKey : currentSummary);
        String newSummary = joinTitle(baseSummary, estimateSuffix(devHours, qaHours));
        boolean alreadySent = jobRepository.findByRoomIdAndIssueIdOrderByCreatedAtDesc(roomId, issueId).stream()
                .anyMatch(j -> JiraPublishJob.DONE.equals(j.getStatus()));

        if (alreadySent) {
            warnings.add("Esta tarefa já foi enviada. As sub-tarefas daquele envio recebem as horas novas, em vez de serem criadas de novo.");
        }

        List<JiraPublishDtos.Step> steps = new ArrayList<>();
        steps.add(JiraPublishDtos.Step.builder()
                .index(0).kind(JiraPublishStep.RENAME_PARENT).targetKey(parentKey).summary(newSummary).build());

        String devNotes = text(issue, "devNotes");
        String qaNotes = text(issue, "qaNotes");
        for (SquadSubtaskTemplate t : templates) {
            Double hours = "DEV".equals(t.getRole()) ? devHours : "QA".equals(t.getRole()) ? qaHours : null;
            String notes = "DEV".equals(t.getRole()) ? devNotes : "QA".equals(t.getRole()) ? qaNotes : null;
            Map<String, String> vars = vars(parentKey, baseSummary, t.getJiraIssueTypeName(), t.getRole(), hours, notes);
            int createIndex = steps.size();
            steps.add(JiraPublishDtos.Step.builder()
                    .index(createIndex).kind(JiraPublishStep.CREATE_SUBTASK)
                    .issueType(t.getJiraIssueTypeName()).role(t.getRole()).templateId(t.getId())
                    .summary(truncate(render(t.getTitleTemplate(), vars), 255))
                    .estimateHours(hours)
                    .build());
            String comment = isBlank(t.getCommentTemplate()) ? null : render(t.getCommentTemplate(), vars).trim();
            if (!isBlank(comment)) {
                steps.add(JiraPublishDtos.Step.builder()
                        .index(steps.size()).kind(JiraPublishStep.ADD_COMMENT).dependsOnIndex(createIndex)
                        .comment(comment).build());
            }
        }

        if (templates.isEmpty()) {
            // Sem sub-tarefas as notas não têm para onde ir: propomos um comentário na pai, editável e removível.
            String parentComment = parentCommentFromNotes(devNotes, devHours, qaNotes, qaHours);
            if (parentComment != null) {
                steps.add(JiraPublishDtos.Step.builder()
                        .index(steps.size()).kind(JiraPublishStep.ADD_COMMENT).targetKey(parentKey).comment(parentComment).build());
            }
        }

        return JiraPublishDtos.Preview.builder()
                .roomId(room.getId()).issueId(issueId).squadId(squadId)
                .projectKey(projectKeyOf(parentKey)).parentKey(parentKey).parentIssueType(parentType)
                .currentSummary(currentSummary).hoursDeck(hoursDeck).devHours(devHours).qaHours(qaHours)
                .steps(steps).warnings(warnings).alreadySent(alreadySent)
                .build();
    }

    // ------------------------------------------------------------------ envio

    /** Valida os passos editados pelo cliente, grava o job e executa na hora. Devolve o job com o estado final. */
    public JiraPublishDtos.Job submit(String roomId, JiraPublishDtos.SubmitRequest request, String callerId, String callerRole) {
        PokerRoom room = requireRoom(roomId);
        requireRoomParticipant(room, callerId, callerRole);
        if (request == null || isBlank(request.getIssueId())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Informe a tarefa.");
        }
        JsonNode issue = requireIssue(room, request.getIssueId());
        String parentKey = JiraService.assertIssueKey(text(issue, "key"));
        String squadId = room.getTeam();
        if (isBlank(squadId)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A sala não está ligada a uma squad.");
        }
        Creds creds = requireCreds(callerId, squadId);

        JiraPublishJob previous = null;
        for (JiraPublishJob existing : jobRepository.findByRoomIdAndIssueIdOrderByCreatedAtDesc(roomId, request.getIssueId())) {
            if (JiraPublishJob.DONE.equals(existing.getStatus()) && !Boolean.TRUE.equals(request.getResend())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Esta tarefa já foi publicada no Jira (" + existing.getParentKey() + ").");
            }
            if ((JiraPublishJob.RUNNING.equals(existing.getStatus()) || JiraPublishJob.PENDING.equals(existing.getStatus())) && !isStale(existing)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Já existe um envio em andamento para esta tarefa.");
            }
            if (previous == null) previous = existing;
        }

        Set<String> allowedTypes = new HashSet<>();
        for (SquadSubtaskTemplate t : templateRepository.findBySquadIdIgnoreCaseOrderByPositionAsc(squadId)) {
            allowedTypes.add(t.getJiraIssueTypeName().trim().toLowerCase(Locale.ROOT));
        }
        List<JiraPublishStep> steps = validateSteps(request.getSteps(), parentKey, allowedTypes);
        String knownTitle = text(issue, "title");
        for (JiraPublishStep s : steps) {
            // O título que a sala conhecia: se alguém o editou no Jira depois da importação, o envio não desfaz a edição.
            if (JiraPublishStep.RENAME_PARENT.equals(s.getKind()) && knownTitle != null) ((ObjectNode) s.getPayload()).put("knownSummary", knownTitle);
        }
        boolean hoursDeck = "hours".equalsIgnoreCase(room.getDeckType());
        Double devHours = hoursDeck ? parseHours(roleValue(issue, "dev")) : null;
        Double qaHours = hoursDeck ? parseHours(roleValue(issue, "qa")) : null;
        if (previous != null) {
            return resubmit(previous, steps, creds, callerId, devHours, qaHours);
        }

        JiraPublishJob job = JiraPublishJob.builder()
                .id(UUID.randomUUID().toString())
                .squadId(squadId).roomId(roomId).issueId(request.getIssueId())
                .parentKey(parentKey).parentSummary(text(issue, "title"))
                .requestedBy(callerId).status(JiraPublishJob.PENDING)
                .devHours(devHours).qaHours(qaHours)
                .build();
        try {
            // saveAndFlush: o índice único (sala, tarefa) responde aqui, não no commit lá na frente.
            job = jobRepository.saveAndFlush(job);
        } catch (DataIntegrityViolationException e) {
            // Outra requisição passou pela checagem acima ao mesmo tempo e gravou primeiro.
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Já existe um envio para esta tarefa.");
        }
        for (JiraPublishStep s : steps) s.setJobId(job.getId());
        steps = stepRepository.saveAll(steps);
        logEvent(job.getId(), null, null, JiraPublishEvent.SUBMITTED, null,
                "Envio criado com " + steps.size() + (steps.size() == 1 ? " passo." : " passos."), null, callerId);

        run(job, steps, creds, callerId);
        return toDto(job, stepRepository.findByJobIdOrderByPositionAsc(job.getId()));
    }

    /**
     * Novo envio de uma tarefa que já tem um (concluído e revotado depois, com erro ou travado). Reaproveita o mesmo
     * registro: os passos são trocados pelos que a pessoa acabou de conferir e as sub-tarefas que o envio anterior criou
     * são atualizadas, não criadas de novo. O log do envio anterior fica.
     */
    private JiraPublishDtos.Job resubmit(JiraPublishJob job, List<JiraPublishStep> steps, Creds creds, String callerId, Double devHours, Double qaHours) {
        claimOrConflict(job);
        List<JiraPublishStep> old = stepRepository.findByJobIdOrderByPositionAsc(job.getId());
        linkToPreviousSubtasks(steps, old);
        for (JiraPublishStep s : steps) s.setJobId(job.getId());
        steps = stepRepository.saveAll(steps);
        stepRepository.deleteAll(old);
        job.setRequestedBy(callerId);
        job.setDevHours(devHours);
        job.setQaHours(qaHours);
        job.setFinishedAt(null);
        logEvent(job.getId(), null, null, JiraPublishEvent.SUBMITTED, null,
                "Tarefa reenviada com " + steps.size() + (steps.size() == 1 ? " passo." : " passos."), null, callerId);
        run(job, steps, creds, callerId);
        return toDto(job, stepRepository.findByJobIdOrderByPositionAsc(job.getId()));
    }

    /** Liga cada sub-tarefa pedida à que o envio anterior já criou: pelo modelo de origem ou, sem ele, por tipo e título. */
    static void linkToPreviousSubtasks(List<JiraPublishStep> steps, List<JiraPublishStep> old) {
        List<JiraPublishStep> available = new ArrayList<>();
        for (JiraPublishStep o : old) {
            if (JiraPublishStep.CREATE_SUBTASK.equals(o.getKind()) && JiraPublishStep.DONE.equals(o.getStatus()) && o.getResultKey() != null) available.add(o);
        }
        for (JiraPublishStep s : steps) {
            if (!JiraPublishStep.CREATE_SUBTASK.equals(s.getKind())) continue;
            JsonNode p = s.getPayload();
            JiraPublishStep match = null;
            for (JiraPublishStep o : available) {
                JsonNode op = o.getPayload();
                boolean sameType = p.path("issueType").asText("").equalsIgnoreCase(op.path("issueType").asText(""));
                boolean sameTemplate = p.hasNonNull("templateId") && p.path("templateId").equals(op.path("templateId"));
                boolean sameTitle = p.path("summary").asText("").equalsIgnoreCase(op.path("summary").asText(""));
                if (sameType && (sameTemplate || sameTitle)) { match = o; break; }
            }
            if (match == null) continue;
            available.remove(match);
            ObjectNode payload = (ObjectNode) p;
            payload.put("existingKey", match.getResultKey());
            JsonNode sentHours = match.getPayload().path("estimateHours");
            if (sentHours.isNumber()) payload.put("sentHours", sentHours.asDouble());
        }
    }

    /** Só um pedido executa o envio de cada vez; o outro recebe 409 em vez de repetir as ações no Jira. */
    private void claimOrConflict(JiraPublishJob job) {
        LocalDateTime now = LocalDateTime.now();
        boolean busy = JiraPublishJob.RUNNING.equals(job.getStatus()) || JiraPublishJob.PENDING.equals(job.getStatus());
        LocalDateTime before = busy ? now.minusMinutes(STALE_MINUTES) : now.plusMinutes(1);
        if (jobRepository.claim(job.getId(), List.of(job.getStatus()), before, now) == 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Outra pessoa acabou de retomar este envio. Acompanhe pela fila.");
        }
    }

    /** Reexecuta do primeiro passo não concluído, com o token de quem pediu a retentativa. */
    public JiraPublishDtos.Job retry(String roomId, String jobId, String callerId, String callerRole) {
        PokerRoom room = requireRoom(roomId);
        requireRoomParticipant(room, callerId, callerRole);
        JiraPublishJob job = jobRepository.findById(jobId)
                .filter(j -> roomId.equals(j.getRoomId()))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Envio não encontrado."));
        return doRetry(job, callerId);
    }

    /** Mesma retentativa, pela tela de fila da squad (qualquer membro da squad, com o próprio token do Jira). */
    public JiraPublishDtos.Job retryJob(String jobId, String callerId, String callerRole) {
        JiraPublishJob job = requireJobForSquadMember(jobId, callerId, callerRole);
        return doRetry(job, callerId);
    }

    private JiraPublishDtos.Job doRetry(JiraPublishJob job, String callerId) {
        if (JiraPublishJob.DONE.equals(job.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Este envio já foi concluído.");
        }
        if ((JiraPublishJob.RUNNING.equals(job.getStatus()) || JiraPublishJob.PENDING.equals(job.getStatus())) && !isStale(job)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Este envio está em andamento.");
        }
        Creds creds = requireCreds(callerId, job.getSquadId());
        claimOrConflict(job);
        List<JiraPublishStep> steps = stepRepository.findByJobIdOrderByPositionAsc(job.getId());
        for (JiraPublishStep s : steps) {
            if (JiraPublishStep.ERROR.equals(s.getStatus())) {
                s.setStatus(JiraPublishStep.PENDING);
                s.setErrorMessage(null);
            }
        }
        steps = stepRepository.saveAll(steps);
        long pending = steps.stream().filter(s -> !JiraPublishStep.DONE.equals(s.getStatus()) && !JiraPublishStep.SKIPPED.equals(s.getStatus())).count();
        logEvent(job.getId(), null, null, JiraPublishEvent.RETRY, null,
                "Nova tentativa pedida: " + pending + (pending == 1 ? " passo pendente." : " passos pendentes."), null, callerId);
        run(job, steps, creds, callerId);
        return toDto(job, stepRepository.findByJobIdOrderByPositionAsc(job.getId()));
    }

    public List<JiraPublishDtos.Job> listForRoom(String roomId, String callerId, String callerRole) {
        PokerRoom room = requireRoom(roomId);
        requireRoomParticipant(room, callerId, callerRole);
        List<JiraPublishJob> jobs = jobRepository.findByRoomIdOrderByCreatedAtDesc(roomId);
        if (jobs.isEmpty()) return List.of();
        Map<String, List<JiraPublishStep>> byJob = new HashMap<>();
        for (JiraPublishStep s : stepRepository.findByJobIdInOrderByJobIdAscPositionAsc(jobs.stream().map(JiraPublishJob::getId).toList())) {
            byJob.computeIfAbsent(s.getJobId(), k -> new ArrayList<>()).add(s);
        }
        List<JiraPublishDtos.Job> out = new ArrayList<>();
        for (JiraPublishJob j : jobs) out.add(toDto(j, byJob.getOrDefault(j.getId(), List.of())));
        return out;
    }

    // ------------------------------------------------------------------ execução

    /**
     * Executa os passos pendentes na ordem. Para no primeiro erro (os seguintes dependem dele: a sub precisa
     * existir antes do comentário). Sem transação envolvendo as chamadas ao Jira: cada passo grava seu estado
     * assim que termina, então uma queda no meio não perde o que já foi feito.
     */
    void run(JiraPublishJob job, List<JiraPublishStep> steps, Creds creds) {
        run(job, steps, creds, job.getRequestedBy());
    }

    /** `actorId` é quem disparou esta execução (envio ou retentativa) e aparece no log de cada passo. */
    void run(JiraPublishJob job, List<JiraPublishStep> steps, Creds creds, String actorId) {
        job.setStatus(JiraPublishJob.RUNNING);
        job.setErrorMessage(null);
        jobRepository.save(job);
        broadcast(job, steps);

        Map<String, JiraPublishStep> byId = new HashMap<>();
        for (JiraPublishStep s : steps) byId.put(s.getId(), s);
        List<JsonNode> existingSubtasks = null;
        // Sub-tarefas que já pertencem a um passo deste envio: dois modelos com o mesmo tipo e título são duas sub-tarefas,
        // e o segundo não pode reaproveitar a do primeiro.
        Set<String> taken = new HashSet<>();
        for (JiraPublishStep s : steps) {
            if (!JiraPublishStep.CREATE_SUBTASK.equals(s.getKind())) continue;
            if (s.getResultKey() != null) taken.add(s.getResultKey());
            else if (s.getPayload().hasNonNull("existingKey")) taken.add(s.getPayload().get("existingKey").asText());
        }

        for (JiraPublishStep step : steps) {
            if (JiraPublishStep.DONE.equals(step.getStatus()) || JiraPublishStep.SKIPPED.equals(step.getStatus())) continue;
            step.setAttempts((step.getAttempts() == null ? 0 : step.getAttempts()) + 1);
            jobRepository.touch(job.getId(), LocalDateTime.now());
            String note;
            try {
                switch (step.getKind()) {
                    case JiraPublishStep.RENAME_PARENT -> {
                        String desired = step.getPayload().path("summary").asText();
                        JsonNode current = jiraService.getIssue(creds.domain(), creds.token(), step.getTargetKey(), List.of("summary"));
                        String currentSummary = current.path("fields").path("summary").asText("");
                        String known = step.getPayload().path("knownSummary").asText(null);
                        boolean keptEdit = false;
                        if (known != null && editedInJira(known, desired, currentSummary)) {
                            // Alguém mudou o título no Jira e quem enviou não mexeu nele: vale o texto do Jira, só com a estimativa nova.
                            desired = joinTitle(stripEstimateSuffix(currentSummary), suffixOf(desired));
                            keptEdit = true;
                        }
                        if (!desired.trim().equals(currentSummary.trim())) {
                            jiraService.assertSummaryEditable(creds.domain(), creds.token(), step.getTargetKey());
                            jiraService.updateIssueSummary(creds.domain(), creds.token(), step.getTargetKey(), desired);
                            note = "Título de " + step.getTargetKey() + " alterado" + (keptEdit ? "; o texto editado no Jira foi mantido, só a estimativa mudou." : ".");
                            if (keptEdit) ((ObjectNode) step.getPayload()).put("summary", desired);
                        } else {
                            note = "O título de " + step.getTargetKey() + " já estava assim no Jira; nada alterado.";
                        }
                        step.setResultKey(step.getTargetKey());
                    }
                    case JiraPublishStep.CREATE_SUBTASK -> {
                        if (existingSubtasks == null) {
                            existingSubtasks = jiraService.listSubtasks(creds.domain(), creds.token(), job.getParentKey());
                        }
                        String summary = step.getPayload().path("summary").asText();
                        String type = step.getPayload().path("issueType").asText();
                        String mine = step.getPayload().path("existingKey").asText(null);
                        if (mine != null && !hasKey(existingSubtasks, mine)) mine = null; // apagada ou movida no Jira
                        String found = mine != null ? mine : findExisting(existingSubtasks, summary, type, taken);
                        if (found != null) taken.add(found);
                        if (mine != null) {
                            step.setResultKey(mine);
                            Double hours = step.getPayload().hasNonNull("estimateHours") ? step.getPayload().get("estimateHours").asDouble() : null;
                            Double sent = step.getPayload().hasNonNull("sentHours") ? step.getPayload().get("sentHours").asDouble() : null;
                            if (hours != null && !hours.equals(sent)) {
                                jiraService.updateOriginalEstimate(creds.domain(), creds.token(), mine, hours);
                                note = "Estimativa de " + mine + " atualizada para " + formatHours(hours) + "h.";
                            } else {
                                note = "A sub-tarefa " + mine + " já estava com esta estimativa; nada alterado.";
                            }
                        } else if (found != null) {
                            step.setResultKey(found); // já existe: não duplica
                            note = "A sub-tarefa " + found + " já existia no Jira; reaproveitada, nada criado.";
                        } else {
                            Double hours = step.getPayload().hasNonNull("estimateHours") ? step.getPayload().get("estimateHours").asDouble() : null;
                            String created = jiraService.createSubtask(creds.domain(), creds.token(),
                                    projectKeyOf(job.getParentKey()), job.getParentKey(), type, summary, hours);
                            step.setResultKey(created);
                            taken.add(created);
                            ObjectNode fake = objectMapper.createObjectNode();
                            fake.put("key", created);
                            fake.putObject("fields").put("summary", summary).putObject("issuetype").put("name", type);
                            existingSubtasks.add(fake);
                            note = "Sub-tarefa " + created + " criada.";
                        }
                    }
                    case JiraPublishStep.ADD_COMMENT -> {
                        String target = step.getTargetKey();
                        if (target == null && step.getDependsOn() != null) {
                            JiraPublishStep dep = byId.get(step.getDependsOn());
                            target = dep == null ? null : dep.getResultKey();
                        }
                        if (target == null) {
                            throw new JiraService.JiraWriteException(409, "A sub-tarefa deste comentário ainda não foi criada.");
                        }
                        step.setTargetKey(target);
                        String body = step.getPayload().path("body").asText();
                        // Mesmo texto já comentado nesta issue (envio refeito, ou queda entre o Jira e o banco): não repete.
                        String already = findExistingComment(jiraService.listComments(creds.domain(), creds.token(), target), body);
                        if (already != null) {
                            step.setResultKey(already);
                            note = "O mesmo comentário já estava em " + target + "; não repetido.";
                        } else {
                            String id = jiraService.addComment(creds.domain(), creds.token(), target, body);
                            step.setResultKey(id);
                            note = "Comentário publicado em " + target + ".";
                        }
                    }
                    default -> throw new JiraService.JiraWriteException(400, "Tipo de passo desconhecido: " + step.getKind());
                }
                step.setStatus(JiraPublishStep.DONE);
                step.setErrorMessage(null);
                stepRepository.save(step);
                logEvent(job.getId(), step.getPosition(), step.getKind(), JiraPublishEvent.STEP_DONE, true, note, step.getResultKey(), actorId);
            } catch (JiraService.JiraWriteException e) {
                step.setStatus(JiraPublishStep.ERROR);
                step.setErrorMessage(e.getMessage());
                stepRepository.save(step);
                logEvent(job.getId(), step.getPosition(), step.getKind(), JiraPublishEvent.STEP_ERROR, false, e.getMessage(), null, actorId);
                job.setStatus(JiraPublishJob.ERROR);
                job.setErrorMessage("Passo " + (step.getPosition() + 1) + " (" + describeKind(step.getKind()) + "): " + e.getMessage());
                jobRepository.save(job);
                broadcast(job, steps);
                return;
            } catch (RuntimeException e) {
                log.error("Erro inesperado publicando no Jira (job {}, passo {})", job.getId(), step.getPosition(), e);
                step.setStatus(JiraPublishStep.ERROR);
                step.setErrorMessage("Erro inesperado no servidor.");
                stepRepository.save(step);
                logEvent(job.getId(), step.getPosition(), step.getKind(), JiraPublishEvent.STEP_ERROR, false,
                        "Erro inesperado no servidor: " + e.getClass().getSimpleName(), null, actorId);
                job.setStatus(JiraPublishJob.ERROR);
                job.setErrorMessage("Passo " + (step.getPosition() + 1) + " (" + describeKind(step.getKind()) + "): erro inesperado no servidor.");
                jobRepository.save(job);
                broadcast(job, steps);
                return;
            }
        }
        job.setStatus(JiraPublishJob.DONE);
        job.setFinishedAt(LocalDateTime.now());
        jobRepository.save(job);
        logEvent(job.getId(), null, null, JiraPublishEvent.JOB_DONE, true, "Envio concluído: todos os passos foram feitos no Jira.", null, actorId);
        broadcast(job, steps);
    }

    // ------------------------------------------------------------------ fila da squad, log, descarte e conferência

    /** Todos os envios da squad (todas as salas), com quem enviou e de qual sala, para a tela "Envios para o Jira". */
    public JiraPublishDtos.SquadQueue listForSquad(String squadId, String callerId, String callerRole) {
        requireSquadMember(squadId, callerId, callerRole);
        List<JiraPublishJob> jobs = jobRepository.findBySquadIdIgnoreCaseOrderByCreatedAtDesc(squadId, PageRequest.of(0, MAX_QUEUE_JOBS));
        Map<String, List<JiraPublishStep>> byJob = new HashMap<>();
        if (!jobs.isEmpty()) {
            for (JiraPublishStep s : stepRepository.findByJobIdInOrderByJobIdAscPositionAsc(jobs.stream().map(JiraPublishJob::getId).toList())) {
                byJob.computeIfAbsent(s.getJobId(), k -> new ArrayList<>()).add(s);
            }
        }
        Map<String, String> userNames = namesOf(jobs.stream().map(JiraPublishJob::getRequestedBy).toList());
        Map<String, String> roomTitles = new HashMap<>();
        Set<String> roomIds = new HashSet<>();
        for (JiraPublishJob j : jobs) if (j.getRoomId() != null) roomIds.add(j.getRoomId());
        if (!roomIds.isEmpty()) {
            for (PokerRoom r : roomRepository.findAllById(roomIds)) roomTitles.put(r.getId(), r.getTitle());
        }
        List<JiraPublishDtos.Job> out = new ArrayList<>();
        for (JiraPublishJob j : jobs) {
            JiraPublishDtos.Job dto = toDto(j, byJob.getOrDefault(j.getId(), List.of()));
            dto.setRequestedByName(userNames.get(j.getRequestedBy()));
            dto.setRoomTitle(roomTitles.get(j.getRoomId()));
            out.add(dto);
        }
        return JiraPublishDtos.SquadQueue.builder().squadId(squadId).jiraDomain(jiraDomainFor(callerId, squadId)).jobs(out).build();
    }

    /** O log de tentativas do envio, do mais antigo para o mais novo. */
    public List<JiraPublishDtos.Event> listEvents(String jobId, String callerId, String callerRole) {
        requireJobForSquadMember(jobId, callerId, callerRole);
        List<JiraPublishEvent> events = eventRepository.findByJobIdOrderByCreatedAtAsc(jobId, PageRequest.of(0, MAX_EVENTS));
        Map<String, String> names = namesOf(events.stream().map(JiraPublishEvent::getUserId).toList());
        List<JiraPublishDtos.Event> out = new ArrayList<>();
        for (JiraPublishEvent e : events) {
            out.add(JiraPublishDtos.Event.builder()
                    .id(e.getId()).stepPosition(e.getStepPosition()).kind(e.getKind()).action(e.getAction()).ok(e.getOk())
                    .message(e.getMessage()).resultKey(e.getResultKey()).userId(e.getUserId()).userName(names.get(e.getUserId()))
                    .createdAt(e.getCreatedAt()).build());
        }
        return out;
    }

    /**
     * Descarta um envio com erro (ou travado): some da fila para a tarefa poder ser montada de novo. Só apaga o
     * registro no portal. O que já foi feito no Jira continua lá e nada é desfeito; ao reenviar, o título igual e as
     * sub-tarefas e comentários já existentes são reconhecidos e não se repetem.
     */
    public void discard(String jobId, String callerId, String callerRole) {
        JiraPublishJob job = requireJobForSquadMember(jobId, callerId, callerRole);
        boolean mine = callerId != null && callerId.equals(job.getRequestedBy());
        if (!mine && !squadAccessService.canManageSquad(job.getSquadId(), callerId, callerRole)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Só quem fez o envio, a liderança da squad ou administradores descartam um envio.");
        }
        boolean discardable = JiraPublishJob.ERROR.equals(job.getStatus()) || isStale(job);
        if (!discardable) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, JiraPublishJob.DONE.equals(job.getStatus())
                    ? "Este envio já foi concluído; não há o que descartar."
                    : "Este envio está em andamento; espere terminar.");
        }
        List<JiraPublishStep> steps = stepRepository.findByJobIdOrderByPositionAsc(jobId);
        log.info("Envio ao Jira {} ({}) descartado por {}; passos concluídos no Jira: {}", jobId, job.getParentKey(), callerId,
                steps.stream().filter(s -> JiraPublishStep.DONE.equals(s.getStatus())).count());
        jobRepository.delete(job); // passos e log saem junto (ON DELETE CASCADE)
        job.setStatus("DISCARDED");
        broadcast(job, steps);
    }

    /**
     * Confere, só lendo, se o que o envio diz ter feito existe hoje no Jira: o título da pai, cada sub-tarefa criada e
     * cada comentário. Nada é escrito. Passos que não chegaram a ser enviados aparecem como não enviados.
     */
    public JiraPublishDtos.VerifyResult verify(String jobId, String callerId, String callerRole) {
        JiraPublishJob job = requireJobForSquadMember(jobId, callerId, callerRole);
        Creds creds = requireCreds(callerId, job.getSquadId());
        List<JiraPublishStep> steps = stepRepository.findByJobIdOrderByPositionAsc(jobId);
        List<JiraPublishDtos.VerifyCheck> checks = new ArrayList<>();
        int confirmed = 0;
        int done = 0;
        try {
            String currentSummary = null;
            List<JsonNode> subtasks = null;
            Map<String, List<JsonNode>> commentsByIssue = new HashMap<>();
            for (JiraPublishStep s : steps) {
                if (!JiraPublishStep.DONE.equals(s.getStatus())) {
                    checks.add(check(s, "NOT_SENT", JiraPublishStep.ERROR.equals(s.getStatus())
                            ? "Falhou e não foi enviado; use \"Tentar novamente\"." : "Ainda não foi enviado."));
                    continue;
                }
                done++;
                switch (s.getKind()) {
                    case JiraPublishStep.RENAME_PARENT -> {
                        if (currentSummary == null) {
                            currentSummary = jiraService.getIssue(creds.domain(), creds.token(), job.getParentKey(), List.of("summary"))
                                    .path("fields").path("summary").asText("");
                        }
                        String wanted = s.getPayload().path("summary").asText("");
                        if (wanted.trim().equals(currentSummary.trim())) {
                            confirmed++;
                            checks.add(check(s, "OK", "O título no Jira é o enviado."));
                        } else {
                            checks.add(check(s, "DIVERGENT", "No Jira o título é \"" + currentSummary + "\" (foi enviado \"" + wanted
                                    + "\"). Pode ter sido editado depois."));
                        }
                    }
                    case JiraPublishStep.CREATE_SUBTASK -> {
                        if (subtasks == null) subtasks = jiraService.listSubtasks(creds.domain(), creds.token(), job.getParentKey());
                        String key = s.getResultKey();
                        boolean found = key != null && subtasks.stream().anyMatch(n -> key.equalsIgnoreCase(n.path("key").asText("")));
                        if (found) {
                            confirmed++;
                            checks.add(check(s, "OK", "A sub-tarefa " + key + " existe sob " + job.getParentKey() + "."));
                        } else {
                            checks.add(check(s, "DIVERGENT", "A sub-tarefa " + key + " não aparece sob " + job.getParentKey()
                                    + ". Pode ter sido apagada ou movida no Jira."));
                        }
                    }
                    case JiraPublishStep.ADD_COMMENT -> {
                        String target = s.getTargetKey();
                        List<JsonNode> comments = target == null ? List.of() : commentsByIssue.computeIfAbsent(target,
                                k -> jiraService.listComments(creds.domain(), creds.token(), k));
                        String body = s.getPayload().path("body").asText("");
                        if (findExistingComment(comments, body) != null) {
                            confirmed++;
                            checks.add(check(s, "OK", "O comentário está em " + target + "."));
                        } else {
                            checks.add(check(s, "DIVERGENT", "O comentário não aparece em " + target + " entre os 100 mais recentes."));
                        }
                    }
                    default -> checks.add(check(s, "DIVERGENT", "Tipo de passo desconhecido."));
                }
            }
        } catch (JiraService.JiraWriteException e) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Não foi possível conferir no Jira: " + e.getMessage());
        }
        boolean allOk = done > 0 && confirmed == done;
        logEvent(jobId, null, null, JiraPublishEvent.VERIFIED, allOk,
                "Conferido no Jira: " + confirmed + " de " + done + (done == 1 ? " passo concluído confirmado." : " passos concluídos confirmados."),
                null, callerId);
        return JiraPublishDtos.VerifyResult.builder()
                .jobId(jobId).checkedAt(LocalDateTime.now()).allOk(allOk).confirmed(confirmed).total(done).checks(checks).build();
    }

    private static JiraPublishDtos.VerifyCheck check(JiraPublishStep s, String status, String detail) {
        return JiraPublishDtos.VerifyCheck.builder().index(s.getPosition()).kind(s.getKind()).status(status).detail(detail).build();
    }

    private JiraPublishJob requireJobForSquadMember(String jobId, String callerId, String callerRole) {
        JiraPublishJob job = jobRepository.findById(jobId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Envio não encontrado."));
        requireSquadMember(job.getSquadId(), callerId, callerRole);
        return job;
    }

    private void requireSquadMember(String squadId, String callerId, String callerRole) {
        if (!squadAccessService.matchesSquad(squadId, callerId, callerRole)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Acesso restrito a membros desta squad ou administradores.");
        }
    }

    private static boolean isStale(JiraPublishJob job) {
        if (!JiraPublishJob.RUNNING.equals(job.getStatus()) && !JiraPublishJob.PENDING.equals(job.getStatus())) return false;
        LocalDateTime last = job.getUpdatedAt() != null ? job.getUpdatedAt() : job.getCreatedAt();
        return last != null && last.isBefore(LocalDateTime.now().minusMinutes(STALE_MINUTES));
    }

    private Map<String, String> namesOf(List<String> userIds) {
        Set<String> ids = new HashSet<>();
        for (String id : userIds) if (id != null) ids.add(id);
        Map<String, String> out = new HashMap<>();
        if (ids.isEmpty()) return out;
        for (User u : userRepository.findAllById(ids)) out.put(u.getId(), isBlank(u.getName()) ? u.getEmail() : u.getName());
        return out;
    }

    /** Domínio para os links da tela: o configurado pelo usuário, ou o da squad. Sem token envolvido. */
    private String jiraDomainFor(String callerId, String squadId) {
        UserJiraConfig cfg = callerId == null ? null : userJiraConfigRepository.findById(callerId).orElse(null);
        if (cfg != null && !isBlank(cfg.getDomain())) return cfg.getDomain().trim();
        Squad squad = squadRepository.findById(squadId).orElse(null);
        return squad == null || isBlank(squad.getJiraDomain()) ? null : squad.getJiraDomain().trim();
    }

    private static String normalizeBody(String s) {
        return s == null ? "" : s.replace("\r\n", "\n").trim();
    }

    /** Id do comentário que já tem exatamente este texto, ou null. */
    static String findExistingComment(List<JsonNode> comments, String body) {
        String wanted = normalizeBody(body);
        if (wanted.isEmpty() || comments == null) return null;
        for (JsonNode c : comments) {
            if (wanted.equals(normalizeBody(c.path("body").asText(null)))) return c.path("id").asText(null);
        }
        return null;
    }

    /** Grava uma linha do log; nunca derruba o envio se o log falhar. */
    private void logEvent(String jobId, Integer position, String kind, String action, Boolean ok, String message, String resultKey, String actorId) {
        try {
            eventRepository.save(JiraPublishEvent.builder()
                    .id(UUID.randomUUID().toString()).jobId(jobId).stepPosition(position).kind(kind).action(action).ok(ok)
                    .message(truncate(message, 2000)).resultKey(truncate(resultKey, 60)).userId(actorId)
                    .createdAt(LocalDateTime.now()).build());
        } catch (RuntimeException e) {
            log.warn("Falha ao gravar o log do envio {}: {}", jobId, e.getMessage());
        }
    }

    // ------------------------------------------------------------------ validação

    List<JiraPublishStep> validateSteps(List<JiraPublishDtos.Step> in, String parentKey, Set<String> allowedTypes) {
        if (in == null || in.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Nenhum passo para publicar.");
        }
        if (in.size() > MAX_STEPS) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Envio com passos demais (máx. " + MAX_STEPS + ").");
        }
        List<JiraPublishStep> out = new ArrayList<>();
        Map<Integer, String> createIdsByIndex = new HashMap<>();
        boolean renamed = false;
        for (int i = 0; i < in.size(); i++) {
            JiraPublishDtos.Step s = in.get(i);
            String kind = s.getKind() == null ? "" : s.getKind().trim();
            if (!KINDS.contains(kind)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Passo " + (i + 1) + ": ação não permitida.");
            }
            ObjectNode payload = objectMapper.createObjectNode();
            JiraPublishStep.JiraPublishStepBuilder b = JiraPublishStep.builder()
                    .id(UUID.randomUUID().toString()).position(i).kind(kind).status(JiraPublishStep.PENDING).attempts(0);
            switch (kind) {
                case JiraPublishStep.RENAME_PARENT -> {
                    if (renamed) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Só um passo pode renomear a issue pai.");
                    renamed = true;
                    String summary = s.getSummary() == null ? "" : s.getSummary().trim();
                    if (summary.isEmpty() || summary.length() > 255) {
                        throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Novo título da pai vazio ou maior que 255 caracteres.");
                    }
                    payload.put("summary", summary);
                    b.targetKey(parentKey); // nunca outra issue
                }
                case JiraPublishStep.CREATE_SUBTASK -> {
                    String type = s.getIssueType() == null ? "" : s.getIssueType().trim();
                    if (type.isEmpty() || !allowedTypes.contains(type.toLowerCase(Locale.ROOT))) {
                        throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                                "Passo " + (i + 1) + ": o tipo \"" + type + "\" não está entre as sub-tarefas configuradas da squad.");
                    }
                    String summary = s.getSummary() == null ? "" : s.getSummary().trim();
                    if (summary.isEmpty()) {
                        throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Passo " + (i + 1) + ": título da sub-tarefa vazio.");
                    }
                    if (s.getEstimateHours() != null && (s.getEstimateHours() < 0 || s.getEstimateHours() > 10_000)) {
                        throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Passo " + (i + 1) + ": horas inválidas.");
                    }
                    payload.put("issueType", type);
                    payload.put("summary", truncate(summary, 255));
                    if (s.getEstimateHours() != null && s.getEstimateHours() > 0) payload.put("estimateHours", s.getEstimateHours());
                    if (s.getRole() != null) payload.put("role", s.getRole());
                    if (s.getTemplateId() != null) payload.put("templateId", s.getTemplateId());
                    b.targetKey(parentKey);
                    JiraPublishStep built = b.payload(payload).build();
                    createIdsByIndex.put(i, built.getId());
                    out.add(built);
                    continue;
                }
                case JiraPublishStep.ADD_COMMENT -> {
                    String body = s.getComment() == null ? "" : s.getComment().trim();
                    if (body.isEmpty()) {
                        throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Passo " + (i + 1) + ": comentário vazio.");
                    }
                    if (body.length() > MAX_COMMENT_LENGTH) {
                        throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Passo " + (i + 1) + ": comentário longo demais.");
                    }
                    // Comentário só em sub-tarefa criada por este mesmo envio ou na própria issue pai: nunca em issue avulsa.
                    Integer dep = s.getDependsOnIndex();
                    if (dep != null) {
                        if (!createIdsByIndex.containsKey(dep)) {
                            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                                    "Passo " + (i + 1) + ": o comentário precisa apontar para uma sub-tarefa criada neste envio.");
                        }
                        b.dependsOn(createIdsByIndex.get(dep));
                    } else {
                        String target = s.getTargetKey() == null ? "" : s.getTargetKey().trim();
                        if (!parentKey.equalsIgnoreCase(target)) {
                            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                                    "Passo " + (i + 1) + ": comentário sem sub-tarefa só pode ir na issue pai " + parentKey + ".");
                        }
                        b.targetKey(parentKey);
                    }
                    payload.put("body", body);
                }
                default -> throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Passo " + (i + 1) + ": ação não permitida.");
            }
            out.add(b.payload(payload).build());
        }
        return out;
    }

    // ------------------------------------------------------------------ apoio

    /** Notas da sala viram "DEV (10h):", quebra de linha, texto; depois "QA (4h):" idem. Null sem nota nenhuma. */
    static String parentCommentFromNotes(String devNotes, Double devHours, String qaNotes, Double qaHours) {
        StringBuilder sb = new StringBuilder();
        if (!isBlank(devNotes)) {
            sb.append("DEV").append(devHours != null && devHours > 0 ? " (" + formatHours(devHours) + "h)" : "").append(':').append('\n').append(devNotes.trim());
        }
        if (!isBlank(qaNotes)) {
            if (sb.length() > 0) sb.append('\n').append('\n');
            sb.append("QA").append(qaHours != null && qaHours > 0 ? " (" + formatHours(qaHours) + "h)" : "").append(':').append('\n').append(qaNotes.trim());
        }
        return sb.length() == 0 ? null : truncate(sb.toString(), MAX_COMMENT_LENGTH);
    }

    static String stripEstimateSuffix(String title) {
        if (title == null) return "";
        Matcher m = ESTIMATE_SUFFIX.matcher(title);
        String t = m.find() && m.start() > 0 ? title.substring(0, m.start()) : title;
        return t.trim();
    }

    /** O sufixo de estimativa de um título (com o espaço antes), ou vazio. */
    static String suffixOf(String title) {
        if (title == null) return "";
        Matcher m = ESTIMATE_SUFFIX.matcher(title);
        return m.find() && m.start() > 0 ? " " + title.substring(m.start()).trim() : "";
    }

    /** Título + sufixo no limite de 255 do Jira: quem encolhe é o texto, nunca a estimativa. */
    static String joinTitle(String base, String suffix) {
        int room = 255 - suffix.length();
        return (base.length() > room ? base.substring(0, room).trim() : base) + suffix;
    }

    /** O título mudou no Jira desde a importação, e quem enviou manteve o que a sala conhecia? */
    static boolean editedInJira(String known, String desired, String current) {
        String knownBase = stripEstimateSuffix(known);
        String currentBase = stripEstimateSuffix(current);
        String desiredBase = stripEstimateSuffix(desired);
        boolean senderKept = desiredBase.equals(knownBase) || (desired.trim().length() >= 250 && knownBase.startsWith(desiredBase));
        return senderKept && !currentBase.isEmpty() && !currentBase.equals(knownBase);
    }

    static String estimateSuffix(Double devHours, Double qaHours) {
        List<String> parts = new ArrayList<>();
        // Papel sem estimativa (ou com 0h) fica fora do sufixo: "(DEV 10h)" em vez de "(DEV 10h / QA 0h)".
        if (devHours != null && devHours > 0) parts.add("DEV " + formatHours(devHours) + "h");
        if (qaHours != null && qaHours > 0) parts.add("QA " + formatHours(qaHours) + "h");
        return parts.isEmpty() ? "" : " (" + String.join(" / ", parts) + ")";
    }

    static String formatHours(double h) {
        if (h == Math.rint(h)) return String.valueOf((long) h);
        return String.valueOf(h).replace('.', ',');
    }

    /** "10", "10h", "1,5", "1.5h" → horas; "?", "☕", vazio → null. */
    static Double parseHours(String raw) {
        if (raw == null) return null;
        String s = raw.trim().toLowerCase(Locale.ROOT).replace("h", "").replace(',', '.').trim();
        if (s.isEmpty()) return null;
        try {
            double v = Double.parseDouble(s);
            return v < 0 ? null : v;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    static Map<String, String> vars(String parentKey, String baseSummary, String type, String role, Double hours, String notes) {
        Map<String, String> v = new HashMap<>();
        v.put("pai", parentKey);
        v.put("resumo", baseSummary == null ? "" : baseSummary);
        v.put("tipo", type == null ? "" : type);
        v.put("papel", role == null ? "" : role);
        v.put("horas", hours == null ? "" : formatHours(hours) + "h");
        v.put("notas", notes == null ? "" : notes);
        return v;
    }

    static String render(String template, Map<String, String> vars) {
        if (template == null) return "";
        String out = template;
        for (Map.Entry<String, String> e : vars.entrySet()) {
            out = out.replace("{" + e.getKey() + "}", e.getValue());
        }
        return out;
    }

    static String projectKeyOf(String issueKey) {
        int dash = issueKey.lastIndexOf('-');
        return dash > 0 ? issueKey.substring(0, dash) : issueKey;
    }

    private static boolean hasKey(List<JsonNode> subtasks, String key) {
        return subtasks != null && subtasks.stream().anyMatch(n -> key.equalsIgnoreCase(n.path("key").asText("")));
    }

    private static String findExisting(List<JsonNode> subtasks, String summary, String type, Set<String> taken) {
        if (subtasks == null) return null;
        for (JsonNode s : subtasks) {
            if (taken.contains(s.path("key").asText(""))) continue;
            String sum = s.path("fields").path("summary").asText("");
            String typ = s.path("fields").path("issuetype").path("name").asText("");
            if (sum.trim().equalsIgnoreCase(summary.trim()) && typ.trim().equalsIgnoreCase(type.trim())) {
                return s.path("key").asText(null);
            }
        }
        return null;
    }

    private List<SquadSubtaskTemplate> templatesFor(String squadId, String parentType) {
        List<SquadSubtaskTemplate> all = templateRepository.findBySquadIdIgnoreCaseOrderByPositionAsc(squadId);
        List<SquadSubtaskTemplate> out = new ArrayList<>();
        for (SquadSubtaskTemplate t : all) {
            if (!Boolean.TRUE.equals(t.getActive())) continue;
            if (isBlank(t.getParentIssueType()) || (parentType != null && t.getParentIssueType().trim().equalsIgnoreCase(parentType.trim()))) {
                out.add(t);
            }
        }
        return out;
    }

    private Creds requireCreds(String callerId, String squadId) {
        UserJiraConfig cfg = callerId == null ? null : userJiraConfigRepository.findById(callerId).orElse(null);
        if (cfg == null || isBlank(cfg.getToken())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Configure seu token do Jira no perfil antes de publicar.");
        }
        String domain = cfg.getDomain();
        if (isBlank(domain)) {
            Squad squad = squadRepository.findById(squadId).orElse(null);
            domain = squad == null ? null : squad.getJiraDomain();
        }
        if (isBlank(domain)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Nenhum domínio do Jira configurado.");
        }
        return new Creds(domain, cfg.getToken());
    }

    private PokerRoom requireRoom(String roomId) {
        return roomRepository.findById(roomId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Sala não encontrada."));
    }

    private JsonNode requireIssue(PokerRoom room, String issueId) {
        JsonNode queue = room.getIssuesQueue();
        if (queue != null && queue.isArray() && issueId != null) {
            for (JsonNode item : queue) {
                if (item.isObject() && issueId.equals(item.path("id").asText(null))) return item;
            }
        }
        throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Tarefa não encontrada na sala.");
    }

    /** Mesma regra do PokerService: criador, participante com entrada registrada, ADMIN, LEAD só em legacy; com off, liderança da squad por vínculo. */
    private void requireRoomParticipant(PokerRoom room, String callerId, String callerRole) {
        if (leadPolicy.isPrivileged(callerRole)) return;
        if (leadPolicy.isOff() && callerId != null && room.getTeam() != null && squadAccessService.hasLeadershipLink(callerId, room.getTeam())) return;
        if (callerId != null && callerId.equals(room.getCreatorId())) return;
        if (callerId != null && participantRepository.existsById(room.getId() + "_" + callerId)) return;
        throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Apenas participantes da sala podem publicar no Jira.");
    }

    private void broadcast(JiraPublishJob job, List<JiraPublishStep> steps) {
        try {
            if (job.getRoomId() != null) webSocketHandler.broadcastEvent(job.getRoomId(), WS_EVENT, toDto(job, steps));
        } catch (RuntimeException e) {
            log.warn("Falha ao avisar a sala {} sobre a publicação no Jira: {}", job.getRoomId(), e.getMessage());
        }
    }

    JiraPublishDtos.Job toDto(JiraPublishJob job, List<JiraPublishStep> steps) {
        Map<String, Integer> indexById = new HashMap<>();
        for (JiraPublishStep s : steps) indexById.put(s.getId(), s.getPosition());
        List<JiraPublishDtos.Step> dtoSteps = new ArrayList<>();
        for (JiraPublishStep s : steps) {
            JsonNode p = s.getPayload();
            dtoSteps.add(JiraPublishDtos.Step.builder()
                    .index(s.getPosition()).kind(s.getKind()).targetKey(s.getTargetKey())
                    .dependsOnIndex(s.getDependsOn() == null ? null : indexById.get(s.getDependsOn()))
                    .summary(p.hasNonNull("summary") ? p.get("summary").asText() : null)
                    .issueType(p.hasNonNull("issueType") ? p.get("issueType").asText() : null)
                    .estimateHours(p.hasNonNull("estimateHours") ? p.get("estimateHours").asDouble() : null)
                    .role(p.hasNonNull("role") ? p.get("role").asText() : null)
                    .templateId(p.hasNonNull("templateId") ? p.get("templateId").asText() : null)
                    .comment(p.hasNonNull("body") ? p.get("body").asText() : null)
                    .status(s.getStatus()).resultKey(s.getResultKey()).errorMessage(s.getErrorMessage()).attempts(s.getAttempts())
                    .build());
        }
        return JiraPublishDtos.Job.builder()
                .id(job.getId()).squadId(job.getSquadId()).roomId(job.getRoomId()).issueId(job.getIssueId())
                .parentKey(job.getParentKey()).parentSummary(job.getParentSummary()).requestedBy(job.getRequestedBy())
                .status(job.getStatus()).errorMessage(job.getErrorMessage())
                .createdAt(job.getCreatedAt()).updatedAt(job.getUpdatedAt()).finishedAt(job.getFinishedAt())
                .devHours(job.getDevHours()).qaHours(job.getQaHours())
                .steps(dtoSteps).stale(isStale(job))
                .build();
    }

    private static String describeKind(String kind) {
        return switch (kind) {
            case JiraPublishStep.RENAME_PARENT -> "renomear a issue pai";
            case JiraPublishStep.CREATE_SUBTASK -> "criar sub-tarefa";
            case JiraPublishStep.ADD_COMMENT -> "comentar";
            default -> kind;
        };
    }

    private static String text(JsonNode node, String field) {
        JsonNode v = node.path(field);
        if (v.isMissingNode() || v.isNull()) return null;
        String s = v.asText().trim();
        return s.isEmpty() ? null : s;
    }

    /** Horas do papel: devPoints/qaPoints, ou rolePoints[dev|qa]. */
    private static String roleValue(JsonNode issue, String role) {
        String direct = text(issue, role + "Points");
        if (direct != null) return direct;
        JsonNode rp = issue.path("rolePoints");
        if (rp.isObject()) {
            String v = text(rp, role);
            if (v != null) return v;
            v = text(rp, role.toUpperCase(Locale.ROOT));
            if (v != null) return v;
        }
        return null;
    }

    private static String truncate(String s, int max) {
        if (s == null) return null;
        return s.length() <= max ? s : s.substring(0, max);
    }

    private static boolean isBlank(String s) {
        return s == null || s.trim().isEmpty();
    }
}

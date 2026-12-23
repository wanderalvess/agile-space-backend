package com.agilespace.backend.service;

import com.agilespace.backend.domain.Squad;
import com.agilespace.backend.domain.SquadPersonConfig;
import com.agilespace.backend.domain.SquadMember;
import com.agilespace.backend.repository.SquadMemberRepository;
import com.agilespace.backend.repository.SquadPersonConfigRepository;
import com.agilespace.backend.repository.SquadRepository;
import com.fasterxml.jackson.databind.JsonNode;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Supplier;

import static com.agilespace.backend.domain.SquadPersonConfig.GLOBAL_SPRINT_ID;

/**
 * Papel/capacidade por pessoa com herança campo a campo: sprint atual → sprint anterior
 * mais recente do squad com valor pro campo → default global do squad → default fixo
 * (8h/dia, sem papel). Transliterado de person-config.js, sem a maquinaria de
 * escopo/redação de identidade daquele arquivo — aqui a pessoa já é identificada por
 * jiraAccountId estável, não por displayName. Ver plano de unificação Squad Pulse +
 * Fase 6.
 */
@Service
@RequiredArgsConstructor
public class SquadCapacityService {

    private static final double DEFAULT_HORAS_PRODUTIVAS = 6.0; // o mesmo padrão do Resumo e da Próxima sprint
    private static final List<String> VALID_PAPEIS = List.of("", "DEV", "QA");

    private final SquadPersonConfigRepository repository;
    private final SquadRepository squadRepository;

    /** Opcional (testes unitários antigos não o passam): sem ele, o fim da herança volta a ser as 6h fixas. */
    @Autowired(required = false)
    private SquadMemberRepository memberRepository;

    /** Origem das horas quando nenhuma configuração por sprint/global existe: a Equipe, depois o padrão da squad. */
    public static final String SOURCE_EQUIPE = "EQUIPE";
    public static final String SOURCE_SQUAD = "SQUAD";

    public record ResolvedPersonConfig(
            String jiraAccountId,
            String papel, int diasCodificacaoTeste, int diasRegressivo, double horasProdutivas,
            boolean papelInherited, boolean diasCodificacaoTesteInherited, boolean diasRegressivoInherited, boolean horasProdutivasInherited,
            String papelSource, String diasCodificacaoTesteSource, String diasRegressivoSource, String horasProdutivasSource
    ) {
        // Capacity por período: dias × horas produtivas/dia. Nunca soma dias com horas.
        public double capacityCodificacaoTesteHours() { return horasProdutivas * diasCodificacaoTeste; }
        public double capacityRegressivoHours() { return diasRegressivo * horasProdutivas; }
        // Total das duas fases — o que qualquer consumidor de "capacidade da pessoa" deve usar.
        public double capacityHours() { return capacityCodificacaoTesteHours() + capacityRegressivoHours(); }
    }

    private record FieldResolution<T>(T value, boolean inherited, String source) {
        static <T> FieldResolution<T> empty() { return new FieldResolution<>(null, false, null); }
    }

    @Transactional
    public SquadPersonConfig save(String squadId, String jiraAccountId, String sprintId, SquadPersonConfig updates) {
        validate(updates);
        String effectiveSprintId = (sprintId == null || sprintId.isBlank()) ? GLOBAL_SPRINT_ID : sprintId;
        String dbId = squadId + "_" + effectiveSprintId + "_" + jiraAccountId;

        SquadPersonConfig target = repository.findById(dbId).orElseGet(SquadPersonConfig::new);
        target.setDbId(dbId);
        target.setSquadId(squadId);
        target.setSprintId(effectiveSprintId);
        target.setJiraAccountId(jiraAccountId);
        // Papel aceita string vazia como valor explícito ("removido do time") — só null
        // (campo ausente no payload) preserva o que já existia.
        if (updates.getPapel() != null) target.setPapel(updates.getPapel());
        if (updates.getDiasCodificacaoTeste() != null) target.setDiasCodificacaoTeste(updates.getDiasCodificacaoTeste());
        if (updates.getDiasRegressivo() != null) target.setDiasRegressivo(updates.getDiasRegressivo());
        if (updates.getHorasProdutivas() != null) target.setHorasProdutivas(updates.getHorasProdutivas());
        target.setUpdatedAt(Instant.now().toString());
        return repository.save(target);
    }

    private void validate(SquadPersonConfig c) {
        if (c.getPapel() != null && !VALID_PAPEIS.contains(c.getPapel())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Papel inválido: use DEV, QA ou vazio.");
        }
        validateDias(c.getDiasCodificacaoTeste(), "Dias de Codificação/Teste");
        validateDias(c.getDiasRegressivo(), "Dias de Regressivo");
        if (c.getHorasProdutivas() != null) {
            double horas = c.getHorasProdutivas();
            if (horas < 0 || horas > 24) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Horas produtivas/dia: use um valor entre 0 e 24.");
            }
            double scaled = horas * 100;
            if (Math.abs(scaled - Math.round(scaled)) >= 1e-9) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Horas produtivas/dia: use no máximo 2 casas decimais (ex.: 5,12 ou 5.12).");
            }
        }
    }

    private void validateDias(Integer dias, String label) {
        if (dias != null && (dias < 0 || dias > 31)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, label + ": use um valor entre 0 e 31.");
        }
    }

    @Transactional(readOnly = true)
    public ResolvedPersonConfig resolve(String squadId, String currentSprintId, String jiraAccountId) {
        return resolveWith(squadRepository.findById(squadId).orElse(null), currentSprintId, jiraAccountId,
                sprint -> loadOrEmpty(squadId, sprint, jiraAccountId), () -> teamHours(squadId, jiraAccountId));
    }

    /**
     * O mesmo que {@link #resolve}, para o time inteiro, lendo as configurações da squad uma vez só. Pessoa a pessoa eram
     * quatro campos vezes o número de sprints em consultas, e a lista de planejamentos repetia isso por plano.
     */
    @Transactional(readOnly = true)
    public Map<String, ResolvedPersonConfig> resolveAll(String squadId, String currentSprintId, List<SquadMember> members) {
        Map<String, SquadPersonConfig> byKey = new HashMap<>();
        for (SquadPersonConfig c : repository.findBySquadId(squadId)) byKey.put(c.getSprintId() + "|" + c.getJiraAccountId(), c);
        Squad squad = squadRepository.findById(squadId).orElse(null);
        Map<String, ResolvedPersonConfig> out = new HashMap<>();
        for (SquadMember m : members) {
            String acc = m.getJiraAccountId();
            out.put(acc, resolveWith(squad, currentSprintId, acc,
                    sprint -> byKey.getOrDefault(sprint + "|" + acc, new SquadPersonConfig()), m::getCapacityHoursPerDay));
        }
        return out;
    }

    /**
     * Copia o que foi definido em {@code fromSprintId} para {@code toSprintId} (planejamento feito à mão que depois é
     * ligado à sprint do Jira). Campo definido na origem prevalece; o que ela não define fica como está no destino.
     */
    @Transactional
    public void copySprint(String squadId, String fromSprintId, String toSprintId) {
        for (SquadPersonConfig c : repository.findBySquadIdAndSprintId(squadId, fromSprintId)) {
            save(squadId, c.getJiraAccountId(), toSprintId, c);
        }
    }

    private ResolvedPersonConfig resolveWith(Squad squad, String currentSprintId, String jiraAccountId,
                                             Function<String, SquadPersonConfig> lookup, Supplier<Double> teamHours) {
        List<String> priorSprintIds = priorSprintIdsMostRecentFirst(squad, currentSprintId);

        FieldResolution<String> papel = resolveField(currentSprintId, priorSprintIds, lookup, SquadPersonConfig::getPapel);
        FieldResolution<Integer> diasCodTeste = resolveField(currentSprintId, priorSprintIds, lookup, SquadPersonConfig::getDiasCodificacaoTeste);
        FieldResolution<Integer> diasRegressivo = resolveField(currentSprintId, priorSprintIds, lookup, SquadPersonConfig::getDiasRegressivo);
        FieldResolution<Double> horas = resolveField(currentSprintId, priorSprintIds, lookup, SquadPersonConfig::getHorasProdutivas);

        // Sem valor por sprint nem global: a hora padrão da pessoa é a da Equipe, depois a do padrão da squad, depois 6h.
        if (horas.value() == null) horas = defaultHours(squad, teamHours.get());

        return new ResolvedPersonConfig(
                jiraAccountId,
                papel.value() != null ? papel.value() : "",
                diasCodTeste.value() != null ? diasCodTeste.value() : 0,
                diasRegressivo.value() != null ? diasRegressivo.value() : 0,
                horas.value() != null ? horas.value() : DEFAULT_HORAS_PRODUTIVAS,
                papel.inherited(), diasCodTeste.inherited(), diasRegressivo.inherited(), horas.inherited(),
                papel.source(), diasCodTeste.source(), diasRegressivo.source(), horas.source()
        );
    }

    /**
     * Horas por dia da pessoa quando o planner não tem valor próprio: a linha dela na Equipe é a fonte (é o que o
     * acompanhamento e o aviso diário usam), depois o padrão da squad. Sem nenhum dos dois, as 8h fixas.
     */
    private static FieldResolution<Double> defaultHours(Squad squad, Double fromTeam) {
        if (fromTeam != null && fromTeam > 0) return new FieldResolution<>(fromTeam, true, SOURCE_EQUIPE);
        Double squadDefault = squad != null ? squad.getDefaultDailyCapacityHours() : null;
        if (squadDefault != null && squadDefault > 0) return new FieldResolution<>(squadDefault, true, SOURCE_SQUAD);
        return FieldResolution.empty();
    }

    private Double teamHours(String squadId, String jiraAccountId) {
        if (memberRepository == null || jiraAccountId == null) return null;
        return memberRepository.findBySquadIdAndJiraAccountId(squadId, jiraAccountId)
                .map(SquadMember::getCapacityHoursPerDay).orElse(null);
    }

    private <T> FieldResolution<T> resolveField(String currentSprintId, List<String> priorSprintIds,
                                                 Function<String, SquadPersonConfig> lookup, Function<SquadPersonConfig, T> extractor) {
        if (currentSprintId != null && !currentSprintId.isBlank()) {
            T value = extractor.apply(lookup.apply(currentSprintId));
            if (value != null) return new FieldResolution<>(value, false, null);
        }
        for (String priorSprintId : priorSprintIds) {
            T value = extractor.apply(lookup.apply(priorSprintId));
            if (value != null) return new FieldResolution<>(value, true, priorSprintId);
        }
        T globalValue = extractor.apply(lookup.apply(GLOBAL_SPRINT_ID));
        if (globalValue != null) {
            return new FieldResolution<>(globalValue, currentSprintId != null && !currentSprintId.isBlank(), GLOBAL_SPRINT_ID);
        }
        return FieldResolution.empty();
    }

    private SquadPersonConfig loadOrEmpty(String squadId, String sprintId, String jiraAccountId) {
        return repository.findBySquadIdAndSprintIdAndJiraAccountId(squadId, sprintId, jiraAccountId).orElseGet(SquadPersonConfig::new);
    }

    // Lista de sprints anteriores do squad, mais recente primeiro — equivalente ao
    // "priorSprintIdsSameBoard" do painel anterior: aqui "mesmo board" já é implícito (um squad =
    // um board/projeto Jira), então basta olhar o próprio sprintHistory que o sync já mantém.
    // Sprint que já está no histórico só herda das que começaram antes dela: sem isso, abrir uma sprint passada
    // mostrava a capacidade herdada de uma sprint mais nova.
    private static List<String> priorSprintIdsMostRecentFirst(Squad squad, String currentSprintId) {
        if (squad == null || squad.getSprintHistory() == null || !squad.getSprintHistory().isArray()) {
            return List.of();
        }
        List<JsonNode> entries = new ArrayList<>();
        squad.getSprintHistory().forEach(entries::add);
        String currentStart = entries.stream()
                .filter(e -> e.path("sprintId").asText("").equals(currentSprintId))
                .map(e -> e.path("sprintStart").asText("")).findFirst().orElse("");
        return entries.stream()
                .filter(e -> {
                    String id = e.path("sprintId").asText("");
                    return !id.isBlank() && !id.equals(currentSprintId)
                            && (currentStart.isBlank() || e.path("sprintStart").asText("").compareTo(currentStart) < 0);
                })
                .sorted((a, b) -> b.path("sprintStart").asText("").compareTo(a.path("sprintStart").asText("")))
                .map(e -> e.path("sprintId").asText(""))
                .toList();
    }
}

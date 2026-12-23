package com.agilespace.backend.service;

import com.agilespace.backend.domain.Squad;
import com.agilespace.backend.domain.SquadPersonConfig;
import com.agilespace.backend.repository.SquadPersonConfigRepository;
import com.agilespace.backend.repository.SquadRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.springframework.web.server.ResponseStatusException;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.when;

public class SquadCapacityServiceTest {

    @Mock private SquadPersonConfigRepository repository;
    @Mock private SquadRepository squadRepository;

    private SquadCapacityService service;
    private final ObjectMapper objectMapper = new ObjectMapper();

    @BeforeEach
    public void setup() {
        MockitoAnnotations.openMocks(this);
        service = new SquadCapacityService(repository, squadRepository);
    }

    private SquadPersonConfig config(String papel, Integer diasCodTeste, Integer diasRegressivo, Double horas) {
        return SquadPersonConfig.builder()
                .papel(papel).diasCodificacaoTeste(diasCodTeste).diasRegressivo(diasRegressivo).horasProdutivas(horas)
                .build();
    }

    private void stubSprintHistory(String squadId, String... sprintIdsOldestFirst) {
        ArrayNode history = objectMapper.createArrayNode();
        int day = 1;
        for (String sprintId : sprintIdsOldestFirst) {
            ObjectNode entry = objectMapper.createObjectNode();
            entry.put("sprintId", sprintId);
            entry.put("sprintStart", String.format("2026-01-%02d", day));
            history.add(entry);
            day += 10;
        }
        Squad squad = Squad.builder().id(squadId).sprintHistory(history).build();
        when(squadRepository.findById(squadId)).thenReturn(Optional.of(squad));
    }

    // ---------- validação ----------

    @Test
    public void save_rejectsInvalidPapel() {
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.save("SQ1", "acc-1", "SPRINT-1", config("TESTER", null, null, null)));
        assertTrue(ex.getReason().contains("Papel inválido"));
    }

    @Test
    public void save_rejectsDiasOutOfRange() {
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.save("SQ1", "acc-1", "SPRINT-1", config(null, 32, null, null)));
        assertTrue(ex.getReason().contains("Codificação/Teste"));
    }

    @Test
    public void save_rejectsHorasOutOfRange() {
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.save("SQ1", "acc-1", "SPRINT-1", config(null, null, null, 25.0)));
        assertTrue(ex.getReason().contains("entre 0 e 24"));
    }

    @Test
    public void save_rejectsHorasWithMoreThanTwoDecimals() {
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.save("SQ1", "acc-1", "SPRINT-1", config(null, null, null, 5.123)));
        assertTrue(ex.getReason().contains("casas decimais"));
    }

    @Test
    public void save_acceptsValidConfigAndDefaultsSprintIdToGlobalWhenBlank() {
        when(repository.findById("SQ1_GLOBAL_acc-1")).thenReturn(Optional.empty());
        when(repository.save(org.mockito.ArgumentMatchers.any())).thenAnswer(inv -> inv.getArgument(0));

        SquadPersonConfig saved = service.save("SQ1", "acc-1", null, config("DEV", 5, 2, 6.5));

        assertEquals("SQ1_GLOBAL_acc-1", saved.getDbId());
        assertEquals(SquadPersonConfig.GLOBAL_SPRINT_ID, saved.getSprintId());
        assertEquals("DEV", saved.getPapel());
    }

    // ---------- resolução com herança ----------

    @Test
    public void resolve_prefersCurrentSprintOverEverything() {
        stubSprintHistory("SQ1");
        when(repository.findBySquadIdAndSprintIdAndJiraAccountId("SQ1", "SPRINT-2", "acc-1"))
                .thenReturn(Optional.of(config("QA", 8, 0, 7.0)));

        SquadCapacityService.ResolvedPersonConfig resolved = service.resolve("SQ1", "SPRINT-2", "acc-1");

        assertEquals("QA", resolved.papel());
        assertFalse(resolved.papelInherited());
        assertEquals(8, resolved.diasCodificacaoTeste());
        assertEquals(7.0, resolved.horasProdutivas());
    }

    @Test
    public void resolve_fallsBackToMostRecentPriorSprintWithAValue() {
        // SPRINT-3 (atual) não tem config nenhuma; SPRINT-2 (mais recente) tem; SPRINT-1 (mais antiga) também tem,
        // mas SPRINT-2 deve vencer por ser a mais recente das duas.
        stubSprintHistory("SQ1", "SPRINT-1", "SPRINT-2");
        when(repository.findBySquadIdAndSprintIdAndJiraAccountId("SQ1", "SPRINT-1", "acc-1"))
                .thenReturn(Optional.of(config("DEV", 3, 3, 8.0)));
        when(repository.findBySquadIdAndSprintIdAndJiraAccountId("SQ1", "SPRINT-2", "acc-1"))
                .thenReturn(Optional.of(config("QA", 5, 1, 6.0)));

        SquadCapacityService.ResolvedPersonConfig resolved = service.resolve("SQ1", "SPRINT-3", "acc-1");

        assertEquals("QA", resolved.papel());
        assertTrue(resolved.papelInherited());
        assertEquals("SPRINT-2", resolved.papelSource());
        assertEquals(5, resolved.diasCodificacaoTeste());
    }

    @Test
    public void resolve_fallsBackToGlobalDefaultWhenNoSprintHasAValue() {
        stubSprintHistory("SQ1", "SPRINT-1");
        when(repository.findBySquadIdAndSprintIdAndJiraAccountId("SQ1", SquadPersonConfig.GLOBAL_SPRINT_ID, "acc-1"))
                .thenReturn(Optional.of(config("DEV", 10, 0, 8.0)));

        SquadCapacityService.ResolvedPersonConfig resolved = service.resolve("SQ1", "SPRINT-2", "acc-1");

        assertEquals("DEV", resolved.papel());
        assertTrue(resolved.papelInherited());
        assertEquals("GLOBAL", resolved.papelSource());
    }

    @Test
    public void resolve_fallsBackToHardDefaultsWhenNothingConfiguredAnywhere() {
        stubSprintHistory("SQ1");

        SquadCapacityService.ResolvedPersonConfig resolved = service.resolve("SQ1", "SPRINT-1", "acc-1");

        assertEquals("", resolved.papel());
        assertEquals(0, resolved.diasCodificacaoTeste());
        assertEquals(0, resolved.diasRegressivo());
        assertEquals(8.0, resolved.horasProdutivas());
        assertFalse(resolved.horasProdutivasInherited());
    }

    @Test
    public void resolve_resolvesEachFieldIndependently() {
        // papel fixado nesta sprint; horas ainda vem da sprint anterior — herança por
        // campo, não um "tudo ou nada" por linha (comportamento real do person-config.js).
        stubSprintHistory("SQ1", "SPRINT-1");
        when(repository.findBySquadIdAndSprintIdAndJiraAccountId("SQ1", "SPRINT-2", "acc-1"))
                .thenReturn(Optional.of(config("QA", null, null, null)));
        when(repository.findBySquadIdAndSprintIdAndJiraAccountId("SQ1", "SPRINT-1", "acc-1"))
                .thenReturn(Optional.of(config("DEV", null, null, 6.0)));

        SquadCapacityService.ResolvedPersonConfig resolved = service.resolve("SQ1", "SPRINT-2", "acc-1");

        assertEquals("QA", resolved.papel());
        assertFalse(resolved.papelInherited());
        assertEquals(6.0, resolved.horasProdutivas());
        assertTrue(resolved.horasProdutivasInherited());
        assertEquals("SPRINT-1", resolved.horasProdutivasSource());
    }

    @Test
    public void resolve_pastSprintDoesNotInheritFromANewerOne() {
        stubSprintHistory("SQ1", "SPRINT-1", "SPRINT-2", "SPRINT-3");
        when(repository.findBySquadIdAndSprintIdAndJiraAccountId("SQ1", "SPRINT-1", "acc-1"))
                .thenReturn(Optional.of(config("DEV", 4, 0, 6.0)));
        when(repository.findBySquadIdAndSprintIdAndJiraAccountId("SQ1", "SPRINT-3", "acc-1"))
                .thenReturn(Optional.of(config("QA", 9, 0, 8.0)));

        SquadCapacityService.ResolvedPersonConfig resolved = service.resolve("SQ1", "SPRINT-2", "acc-1");

        assertEquals("DEV", resolved.papel());
        assertEquals("SPRINT-1", resolved.papelSource());
    }

    @Test
    public void resolveAll_givesTheSameAsOneByOne() {
        stubSprintHistory("SQ1", "SPRINT-1");
        SquadPersonConfig c = config("DEV", 5, 1, null);
        c.setSprintId("SPRINT-1");
        c.setJiraAccountId("acc-1");
        when(repository.findBySquadId("SQ1")).thenReturn(java.util.List.of(c));
        var ana = com.agilespace.backend.domain.SquadMember.builder().jiraAccountId("acc-1").capacityHoursPerDay(6.0).build();
        var bia = com.agilespace.backend.domain.SquadMember.builder().jiraAccountId("acc-2").build();

        var all = service.resolveAll("SQ1", "SPRINT-2", java.util.List.of(ana, bia));

        assertEquals("DEV", all.get("acc-1").papel());
        assertTrue(all.get("acc-1").papelInherited());
        assertEquals(6.0, all.get("acc-1").horasProdutivas());
        assertEquals("", all.get("acc-2").papel());
        assertEquals(8.0, all.get("acc-2").horasProdutivas());
    }

    // ---------- fim da herança: Equipe, padrão da squad, 8h ----------

    private void withTeamRepo(Double teamHours, Double squadDefault) {
        com.agilespace.backend.repository.SquadMemberRepository members = org.mockito.Mockito.mock(com.agilespace.backend.repository.SquadMemberRepository.class);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "memberRepository", members);
        when(members.findBySquadIdAndJiraAccountId("SQ1", "acc-1")).thenReturn(teamHours == null ? Optional.empty()
                : Optional.of(com.agilespace.backend.domain.SquadMember.builder().capacityHoursPerDay(teamHours).build()));
        Squad squad = Squad.builder().id("SQ1").defaultDailyCapacityHours(squadDefault).build();
        when(squadRepository.findById("SQ1")).thenReturn(Optional.of(squad));
    }

    @Test
    public void resolve_withoutAnyConfig_usesTheHoursFromTheTeam() {
        withTeamRepo(6.0, 7.0);
        SquadCapacityService.ResolvedPersonConfig resolved = service.resolve("SQ1", "SPRINT-1", "acc-1");
        assertEquals(6.0, resolved.horasProdutivas());
        assertTrue(resolved.horasProdutivasInherited());
        assertEquals(SquadCapacityService.SOURCE_EQUIPE, resolved.horasProdutivasSource());
    }

    @Test
    public void resolve_personNotInTheTeam_usesTheSquadDefault() {
        withTeamRepo(null, 7.0);
        SquadCapacityService.ResolvedPersonConfig resolved = service.resolve("SQ1", "SPRINT-1", "acc-1");
        assertEquals(7.0, resolved.horasProdutivas());
        assertEquals(SquadCapacityService.SOURCE_SQUAD, resolved.horasProdutivasSource());
    }

    @Test
    public void resolve_nothingAnywhere_keepsTheFixed8Hours() {
        withTeamRepo(null, null);
        SquadCapacityService.ResolvedPersonConfig resolved = service.resolve("SQ1", "SPRINT-1", "acc-1");
        assertEquals(8.0, resolved.horasProdutivas());
        assertFalse(resolved.horasProdutivasInherited());
    }

    @Test
    public void resolve_sprintValueStillBeatsTheTeam() {
        withTeamRepo(6.0, 7.0);
        when(repository.findBySquadIdAndSprintIdAndJiraAccountId("SQ1", "SPRINT-1", "acc-1"))
                .thenReturn(Optional.of(config("DEV", 5, 0, 4.0)));
        SquadCapacityService.ResolvedPersonConfig resolved = service.resolve("SQ1", "SPRINT-1", "acc-1");
        assertEquals(4.0, resolved.horasProdutivas());
        assertFalse(resolved.horasProdutivasInherited());
    }

    // ---------- cálculo de capacidade ----------

    @Test
    public void capacityHours_neverSumsDaysWithHours() {
        stubSprintHistory("SQ1");
        when(repository.findBySquadIdAndSprintIdAndJiraAccountId("SQ1", "SPRINT-1", "acc-1"))
                .thenReturn(Optional.of(config("DEV", 7, 3, 6.0)));

        SquadCapacityService.ResolvedPersonConfig resolved = service.resolve("SQ1", "SPRINT-1", "acc-1");

        assertEquals(42.0, resolved.capacityCodificacaoTesteHours(), 0.0001);
        assertEquals(18.0, resolved.capacityRegressivoHours(), 0.0001);
        assertEquals(60.0, resolved.capacityHours(), 0.0001);
    }
}

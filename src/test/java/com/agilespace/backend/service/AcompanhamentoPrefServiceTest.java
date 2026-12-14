package com.agilespace.backend.service;

import com.agilespace.backend.domain.UserAcompanhamentoPref;
import com.agilespace.backend.domain.UserAcompanhamentoSetting;
import com.agilespace.backend.repository.UserAcompanhamentoPrefRepository;
import com.agilespace.backend.repository.UserAcompanhamentoSettingRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;

import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@DisplayName("AcompanhamentoPrefService - o que cada gestor quer receber no sino")
class AcompanhamentoPrefServiceTest {

    @Mock UserAcompanhamentoPrefRepository prefRepository;
    @Mock UserAcompanhamentoSettingRepository settingRepository;
    AcompanhamentoPrefService service;

    @BeforeEach
    void setup() {
        MockitoAnnotations.openMocks(this);
        service = new AcompanhamentoPrefService(prefRepository, settingRepository);
        when(settingRepository.findById(any())).thenReturn(Optional.empty());
    }

    private static UserAcompanhamentoPref pref(String user, String squad, boolean hours, boolean risk) {
        return UserAcompanhamentoPref.builder().userId(user).squadId(squad).hoursDigest(hours).riskAlert(risk).build();
    }

    @Test
    @DisplayName("Quem nunca escolheu recebe tudo, um aviso por squad: nada muda para quem não mexeu")
    void defaultsAreEverythingOn() {
        var prefs = service.prefsOf("ana", List.of("SQ1", "SQ2"));

        assertFalse(prefs.consolidate());
        assertEquals(List.of(new AcompanhamentoPrefService.SquadPref("SQ1", true, true),
                new AcompanhamentoPrefService.SquadPref("SQ2", true, true)), prefs.squads());
    }

    @Test
    @DisplayName("Devolve a escolha gravada, na ordem das squads pedidas")
    void returnsSavedChoice() {
        when(prefRepository.findByUserId("ana")).thenReturn(List.of(pref("ana", "SQ2", false, true)));
        when(settingRepository.findById("ana")).thenReturn(Optional.of(
                UserAcompanhamentoSetting.builder().userId("ana").consolidate(true).build()));

        var prefs = service.prefsOf("ana", List.of("SQ1", "SQ2"));

        assertTrue(prefs.consolidate());
        assertTrue(prefs.squads().get(0).hoursDigest());
        assertFalse(prefs.squads().get(1).hoursDigest());
        assertTrue(prefs.squads().get(1).riskAlert());
    }

    @Test
    @DisplayName("Grava só as squads que a pessoa lidera e ignora as outras")
    void savesOnlyAllowedSquads() {
        when(prefRepository.findByUserId("ana")).thenReturn(List.of());

        service.save("ana", null, List.of(
                new AcompanhamentoPrefService.SquadPref("SQ1", false, true),
                new AcompanhamentoPrefService.SquadPref("OUTRA", false, false)), List.of("SQ1"));

        ArgumentCaptor<UserAcompanhamentoPref> saved = ArgumentCaptor.forClass(UserAcompanhamentoPref.class);
        verify(prefRepository, times(1)).save(saved.capture());
        assertEquals("SQ1", saved.getValue().getSquadId());
        assertEquals("ana", saved.getValue().getUserId());
        assertFalse(saved.getValue().isHoursDigest());
        assertTrue(saved.getValue().isRiskAlert());
        verify(settingRepository, never()).save(any()); // consolidate nulo não muda o ajuste geral
    }

    @Test
    @DisplayName("Atualiza a linha que já existe em vez de criar outra, e grava o ajuste de juntar as squads")
    void updatesExistingRowAndSetting() {
        UserAcompanhamentoPref old = pref("ana", "SQ1", true, true);
        when(prefRepository.findByUserId("ana")).thenReturn(List.of(old));

        service.save("ana", true, List.of(new AcompanhamentoPrefService.SquadPref("SQ1", true, false)), List.of("SQ1"));

        verify(prefRepository).save(old);
        assertFalse(old.isRiskAlert());
        ArgumentCaptor<UserAcompanhamentoSetting> setting = ArgumentCaptor.forClass(UserAcompanhamentoSetting.class);
        verify(settingRepository).save(setting.capture());
        assertTrue(setting.getValue().isConsolidate());
    }

    @Test
    @DisplayName("Quem quer o aviso: tira só quem desligou aquela squad")
    void wantingFiltersOptOuts() {
        when(prefRepository.findBySquadIdAndUserIdIn(eq("SQ1"), any())).thenReturn(List.of(
                pref("bia", "SQ1", false, true), pref("caio", "SQ1", true, false)));

        assertEquals(Set.of("ana", "caio"), service.wantingHours("SQ1", List.of("ana", "bia", "caio")));
        assertEquals(Set.of("ana", "bia"), service.wantingRisk("SQ1", List.of("ana", "bia", "caio")));
        assertTrue(service.wantingHours("SQ1", List.of()).isEmpty());
    }

    @Test
    @DisplayName("Quem prefere um aviso só: devolve apenas quem ligou")
    void consolidating() {
        when(settingRepository.findByUserIdIn(any())).thenReturn(List.of(
                UserAcompanhamentoSetting.builder().userId("ana").consolidate(true).build(),
                UserAcompanhamentoSetting.builder().userId("bia").consolidate(false).build()));

        assertEquals(Set.of("ana"), service.consolidating(List.of("ana", "bia")));
        assertTrue(service.consolidating(List.of()).isEmpty());
    }

    private static <T> T eq(T v) {
        return org.mockito.ArgumentMatchers.eq(v);
    }
}

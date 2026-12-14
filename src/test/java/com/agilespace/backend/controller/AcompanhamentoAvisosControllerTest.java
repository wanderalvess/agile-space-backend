package com.agilespace.backend.controller;

import com.agilespace.backend.domain.Squad;
import com.agilespace.backend.domain.User;
import com.agilespace.backend.dto.MembershipDto;
import com.agilespace.backend.repository.SquadRepository;
import com.agilespace.backend.repository.UserRepository;
import com.agilespace.backend.security.JwtAuthenticationFilter;
import com.agilespace.backend.service.AcompanhamentoAccess;
import com.agilespace.backend.service.AcompanhamentoPrefService;
import com.agilespace.backend.service.JiraHoursDigestService;
import com.agilespace.backend.service.MembershipService;
import com.agilespace.backend.service.SquadChatService;
import com.agilespace.backend.service.SquadHoursService;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@DisplayName("AcompanhamentoAvisosController - avisos do gestor e Enviar agora, só para liderança")
class AcompanhamentoAvisosControllerTest {

    @Mock UserRepository userRepository;
    @Mock MembershipService membershipService;
    @Mock SquadRepository squadRepository;
    @Mock AcompanhamentoPrefService prefService;
    @Mock JiraHoursDigestService digestService;
    @Mock SquadHoursService squadHoursService;
    AcompanhamentoAvisosController controller;
    HttpServletRequest request;

    @BeforeEach
    void setup() {
        MockitoAnnotations.openMocks(this);
        controller = new AcompanhamentoAvisosController(new AcompanhamentoAccess(userRepository, membershipService),
                prefService, squadRepository, digestService, squadHoursService);
        request = mock(HttpServletRequest.class);
        when(request.getAttribute(JwtAuthenticationFilter.ATTR_USER_ID)).thenReturn("ana");
        User ana = new User();
        ana.setId("ana");
        when(userRepository.findById("ana")).thenReturn(Optional.of(ana));
        when(membershipService.membershipsOf(any())).thenReturn(List.of(membership("SQ1", true), membership("SQ2", false)));
        when(squadHoursService.zone()).thenReturn(ZoneId.of("America/Sao_Paulo"));
        when(squadRepository.findAllById(any())).thenAnswer(i -> {
            java.util.Collection<String> ids = i.getArgument(0);
            return ids.contains("SQ1") ? List.of(squad("SQ1", "DDWMISSI")) : List.of();
        });
        when(squadRepository.findById("SQ1")).thenReturn(Optional.of(squad("SQ1", "DDWMISSI")));
    }

    private static Squad squad(String id, String key) {
        return Squad.builder().id(id).name("Squad " + id).jiraProjectKey(key).build();
    }

    private static MembershipDto membership(String squad, boolean leadership) {
        return new MembershipDto(squad, squad, null, null, "Papel", "KEY", leadership, true, MembershipDto.SCOPE_SQUAD, "JIRA", List.of());
    }

    private static int statusOf(Runnable r) {
        return assertThrows(ResponseStatusException.class, r::run).getStatusCode().value();
    }

    @Test
    @DisplayName("Lista só as squads que a pessoa lidera, com a escolha de cada uma, sem cache")
    void getOnlyLed() {
        when(prefService.prefsOf(eq("ana"), anyList())).thenReturn(new AcompanhamentoPrefService.UserPrefs(true,
                List.of(new AcompanhamentoPrefService.SquadPref("SQ1", false, true))));

        var resp = controller.get(request);

        assertEquals("no-store", resp.getHeaders().getCacheControl());
        assertTrue(resp.getBody().consolidate());
        assertEquals(1, resp.getBody().squads().size());
        var s = resp.getBody().squads().get(0);
        assertEquals("SQ1", s.squadId());
        assertEquals("DDWMISSI", s.key());
        assertFalse(s.hoursDigest());
        assertTrue(s.riskAlert());
    }

    @Test
    @DisplayName("Salvar muda só o que veio, mantém o resto e ignora squad que a pessoa não lidera")
    void saveKeepsUnsentFieldsAndIgnoresOthers() {
        when(prefService.prefsOf(eq("ana"), anyList())).thenReturn(new AcompanhamentoPrefService.UserPrefs(false,
                List.of(new AcompanhamentoPrefService.SquadPref("SQ1", true, false))));

        controller.save(new AcompanhamentoAvisosController.AvisosRequest(true, List.of(
                new AcompanhamentoAvisosController.SquadChange("SQ1", false, null),
                new AcompanhamentoAvisosController.SquadChange("SQ2", false, false))), request);

        ArgumentCaptor<List<AcompanhamentoPrefService.SquadPref>> changes = ArgumentCaptor.forClass(List.class);
        verify(prefService).save(eq("ana"), eq(true), changes.capture(), eq(List.of("SQ1")));
        assertEquals(List.of(new AcompanhamentoPrefService.SquadPref("SQ1", false, false)), changes.getValue());
    }

    @Test
    @DisplayName("Enviar agora numa squad que a pessoa não lidera é 403 e não chama o Jira")
    void sendNowForbiddenWhenNotLed() {
        assertEquals(403, statusOf(() -> controller.sendNow("SQ2", request)));
        verifyNoInteractions(digestService);
    }

    @Test
    @DisplayName("Enviar agora devolve o dia, quantas pessoas, o estado do Chat e a hora")
    void sendNowOk() {
        when(digestService.sendNow(any(), eq("ana"), any(), any())).thenReturn(new JiraHoursDigestService.SendNow(
                JiraHoursDigestService.SendOutcome.SENT, LocalDate.of(2026, 12, 9), 7, SquadChatService.Delivery.SENT, "10:42"));

        var resp = controller.sendNow("SQ1", request);

        assertEquals("no-store", resp.getHeaders().getCacheControl());
        assertEquals(LocalDate.of(2026, 12, 9), resp.getBody().day());
        assertEquals(7, resp.getBody().people());
        assertEquals("SENT", resp.getBody().chat());
        assertEquals("10:42", resp.getBody().at());
    }

    @Test
    @DisplayName("Dois envios seguidos na mesma squad: o segundo é 429 e não relê o Jira")
    void sendNowCooldown() {
        when(digestService.sendNow(any(), any(), any(), any())).thenReturn(new JiraHoursDigestService.SendNow(
                JiraHoursDigestService.SendOutcome.SENT, LocalDate.of(2026, 12, 9), 1, SquadChatService.Delivery.NOT_CONFIGURED, "10:42"));

        controller.sendNow("SQ1", request);

        assertEquals(429, statusOf(() -> controller.sendNow("SQ1", request)));
        verify(digestService, times(1)).sendNow(any(), any(), any(), any());
    }

    @Test
    @DisplayName("Feriado, sem token e sem pessoas viram 4xx com o motivo (o texto só chega ao navegador nas 4xx)")
    void sendNowRefusalsAre4xx() {
        when(digestService.sendNow(any(), any(), any(), any()))
                .thenReturn(new JiraHoursDigestService.SendNow(JiraHoursDigestService.SendOutcome.HOLIDAY, LocalDate.of(2026, 12, 9), 0, null, null))
                .thenReturn(new JiraHoursDigestService.SendNow(JiraHoursDigestService.SendOutcome.NO_TOKEN, LocalDate.of(2026, 12, 9), 0, null, null))
                .thenReturn(new JiraHoursDigestService.SendNow(JiraHoursDigestService.SendOutcome.NO_PEOPLE, LocalDate.of(2026, 12, 9), 0, null, null));
        AcompanhamentoAvisosController c1 = controller;

        assertEquals(409, statusOf(() -> c1.sendNow("SQ1", request)));
        // o intervalo é por pessoa e squad: zera para testar o próximo motivo sem esperar
        org.springframework.test.util.ReflectionTestUtils.setField(controller, "lastSend", new java.util.concurrent.ConcurrentHashMap<String, Long>());
        assertEquals(424, statusOf(() -> c1.sendNow("SQ1", request)));
        org.springframework.test.util.ReflectionTestUtils.setField(controller, "lastSend", new java.util.concurrent.ConcurrentHashMap<String, Long>());
        assertEquals(409, statusOf(() -> c1.sendNow("SQ1", request)));
    }

    @Test
    @DisplayName("Squad sem projeto do Jira não envia")
    void sendNowNeedsJiraProject() {
        when(squadRepository.findById("SQ1")).thenReturn(Optional.of(squad("SQ1", null)));

        assertEquals(409, statusOf(() -> controller.sendNow("SQ1", request)));
        verifyNoInteractions(digestService);
    }
}

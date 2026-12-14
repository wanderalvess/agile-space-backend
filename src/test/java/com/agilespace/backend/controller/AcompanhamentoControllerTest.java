package com.agilespace.backend.controller;

import com.agilespace.backend.domain.User;
import com.agilespace.backend.dto.AcompanhamentoDto;
import com.agilespace.backend.dto.MembershipDto;
import com.agilespace.backend.domain.Squad;
import com.agilespace.backend.repository.SquadRepository;
import com.agilespace.backend.repository.UserRepository;
import com.agilespace.backend.security.JwtAuthenticationFilter;
import com.agilespace.backend.service.MembershipService;
import com.agilespace.backend.service.SquadHoursService;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@DisplayName("AcompanhamentoController - horas do Jira por squad, só para liderança")
class AcompanhamentoControllerTest {

    @Mock UserRepository userRepository;
    @Mock MembershipService membershipService;
    @Mock SquadHoursService squadHoursService;
    @Mock SquadRepository squadRepository;
    @Mock com.agilespace.backend.service.AcompanhamentoDesigneeService designeeService;
    AcompanhamentoController controller;
    HttpServletRequest request;

    @BeforeEach
    void setup() {
        MockitoAnnotations.openMocks(this);
        controller = new AcompanhamentoController(userRepository, membershipService, squadHoursService, squadRepository, designeeService);
        request = mock(HttpServletRequest.class);
        when(request.getAttribute(JwtAuthenticationFilter.ATTR_USER_ID)).thenReturn("ana");
        when(userRepository.findById("ana")).thenReturn(Optional.of(new User()));
        when(squadHoursService.overview(any(), any(), anyInt())).thenReturn(new AcompanhamentoDto("t", "z", List.of(), List.of()));
    }

    private static MembershipDto membership(String squad, boolean leadership) {
        return new MembershipDto(squad, squad, null, null, "Papel", "KEY", leadership, true, MembershipDto.SCOPE_SQUAD, "JIRA", List.of());
    }

    @Test
    @DisplayName("Só as squads em que a pessoa tem liderança entram; a lista nunca vem de parâmetro")
    @SuppressWarnings("unchecked")
    void onlyLeadershipSquads() {
        when(membershipService.membershipsOf(any())).thenReturn(List.of(
                membership("SQ1", true), membership("SQ2", false), membership("SQ3", true)));

        var resp = controller.acompanhamento(5, false, request);

        assertEquals(HttpStatus.OK, resp.getStatusCode());
        assertEquals("no-store", resp.getHeaders().getCacheControl());
        ArgumentCaptor<Collection<String>> led = ArgumentCaptor.forClass(Collection.class);
        verify(squadHoursService).overview(led.capture(), eq("ana"), eq(5));
        assertEquals(List.of("SQ1", "SQ3"), List.copyOf(led.getValue()));
    }

    @Test
    @DisplayName("Quem não lidera nada recebe lista vazia (a tela explica)")
    @SuppressWarnings("unchecked")
    void noLeadershipGetsEmptyList() {
        when(membershipService.membershipsOf(any())).thenReturn(List.of(membership("SQ2", false)));

        controller.acompanhamento(5, false, request);

        ArgumentCaptor<Collection<String>> led = ArgumentCaptor.forClass(Collection.class);
        verify(squadHoursService).overview(led.capture(), eq("ana"), eq(5));
        assertTrue(led.getValue().isEmpty());
    }

    @Test
    @DisplayName("Sessão inválida ou conta que não existe mais: 401")
    void unauthorized() {
        when(request.getAttribute(JwtAuthenticationFilter.ATTR_USER_ID)).thenReturn(null);
        assertEquals(HttpStatus.UNAUTHORIZED, assertThrows(ResponseStatusException.class, () -> controller.acompanhamento(5, false, request)).getStatusCode());

        when(request.getAttribute(JwtAuthenticationFilter.ATTR_USER_ID)).thenReturn("fantasma");
        when(userRepository.findById("fantasma")).thenReturn(Optional.empty());
        assertEquals(HttpStatus.UNAUTHORIZED, assertThrows(ResponseStatusException.class, () -> controller.acompanhamento(5, false, request)).getStatusCode());
        verifyNoInteractions(membershipService);
    }

    @Test
    @DisplayName("atualizar=true pede a leitura forçada do Jira")
    void forcedRefresh() {
        when(squadHoursService.overviewForced(any(), any(), anyInt())).thenReturn(new AcompanhamentoDto("t", "z", List.of(), List.of()));
        var resp = controller.acompanhamento(5, true, request);
        assertEquals(HttpStatus.OK, resp.getStatusCode());
        verify(squadHoursService).overviewForced(any(), eq("ana"), eq(5));
        verify(squadHoursService, never()).overview(any(), any(), anyInt());
    }
    @Test
    @DisplayName("Administrador vê todas as squads com projeto do Jira, sem precisar de vínculo de liderança")
    @SuppressWarnings("unchecked")
    void adminSeesEverySquadWithJira() {
        User admin = new User();
        admin.setRole("ADMIN");
        when(userRepository.findById("ana")).thenReturn(Optional.of(admin));
        when(squadRepository.findAll()).thenReturn(List.of(
                Squad.builder().id("SQ1").jiraProjectKey("K1").build(),
                Squad.builder().id("SQ2").jiraProjectKey("  ").build(),   // sem projeto do Jira: sem horas, fica de fora
                Squad.builder().id("SQ3").jiraProjectKey(null).build(),
                Squad.builder().id("SQ4").jiraProjectKey("K4").build()));
        when(membershipService.membershipsOf(any())).thenReturn(List.of()); // nenhum vínculo

        controller.acompanhamento(5, false, request);

        ArgumentCaptor<Collection<String>> led = ArgumentCaptor.forClass(Collection.class);
        verify(squadHoursService).overview(led.capture(), eq("ana"), eq(5));
        assertEquals(List.of("SQ1", "SQ4"), List.copyOf(led.getValue()));
        verify(membershipService, never()).membershipsOf(any());
    }

    @Test
    @DisplayName("Quem não é administrador nunca recebe a lista de todas as squads")
    void nonAdminNeverGetsAllSquads() {
        when(membershipService.membershipsOf(any())).thenReturn(List.of(membership("SQ2", false)));

        controller.acompanhamento(5, false, request);

        verify(squadRepository, never()).findAll();
    }

    @Test
    @DisplayName("Quem foi designado por uma liderança vê também a squad designada, além das que lidera")
    @SuppressWarnings("unchecked")
    void designatedSquadsAreAdded() {
        when(membershipService.membershipsOf(any())).thenReturn(List.of(membership("SQ1", true)));
        when(designeeService.squadIdsOf("ana")).thenReturn(java.util.Set.of("SQ9"));

        controller.acompanhamento(5, false, request);

        ArgumentCaptor<Collection<String>> led = ArgumentCaptor.forClass(Collection.class);
        verify(squadHoursService).overview(led.capture(), eq("ana"), eq(5));
        assertEquals(List.of("SQ1", "SQ9"), List.copyOf(led.getValue()));
    }
}

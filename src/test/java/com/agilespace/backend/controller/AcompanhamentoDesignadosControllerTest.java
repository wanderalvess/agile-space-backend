package com.agilespace.backend.controller;

import com.agilespace.backend.domain.Squad;
import com.agilespace.backend.domain.User;
import com.agilespace.backend.dto.MembershipDto;
import com.agilespace.backend.repository.SquadRepository;
import com.agilespace.backend.repository.UserRepository;
import com.agilespace.backend.security.JwtAuthenticationFilter;
import com.agilespace.backend.service.AcompanhamentoAccess;
import com.agilespace.backend.service.AcompanhamentoDesigneeService;
import com.agilespace.backend.service.MembershipService;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@DisplayName("AcompanhamentoDesignadosController - só a liderança libera o acesso; o designado só vê")
class AcompanhamentoDesignadosControllerTest {

    @Mock UserRepository userRepository;
    @Mock MembershipService membershipService;
    @Mock SquadRepository squadRepository;
    @Mock AcompanhamentoDesigneeService service;
    AcompanhamentoDesignadosController controller;
    HttpServletRequest request;
    User ana;

    @BeforeEach
    void setup() {
        MockitoAnnotations.openMocks(this);
        controller = new AcompanhamentoDesignadosController(new AcompanhamentoAccess(userRepository, membershipService), service, squadRepository);
        request = mock(HttpServletRequest.class);
        when(request.getAttribute(JwtAuthenticationFilter.ATTR_USER_ID)).thenReturn("ana");
        ana = new User();
        ana.setId("ana");
        when(userRepository.findById("ana")).thenReturn(Optional.of(ana));
        when(membershipService.membershipsOf(any())).thenReturn(List.of(membership("SQ1", true), membership("SQ2", false)));
        when(squadRepository.findById("SQ1")).thenReturn(Optional.of(Squad.builder().id("SQ1").jiraProjectKey("K1").build()));
        when(squadRepository.findAllById(any())).thenReturn(List.of(Squad.builder().id("SQ1").jiraProjectKey("K1").build()));
    }

    private static MembershipDto membership(String squad, boolean leadership) {
        return new MembershipDto(squad, squad, null, null, "Papel", "KEY", leadership, true, MembershipDto.SCOPE_SQUAD, "JIRA", List.of());
    }

    private static AcompanhamentoDesigneeService.SquadDesignees view() {
        return new AcompanhamentoDesigneeService.SquadDesignees("SQ1", "K1", "Squad", List.of(), List.of());
    }

    @Test
    @DisplayName("A lista traz só as squads que a pessoa lidera, sem cache")
    void listOnlyLed() {
        when(service.view(any())).thenReturn(view());

        var resp = controller.list(request);

        assertEquals("no-store", resp.getHeaders().getCacheControl());
        assertEquals(1, resp.getBody().size());
        verify(service, times(1)).view(any());
    }

    @Test
    @DisplayName("Designar e remover numa squad que a pessoa não lidera é 403 e não chama o serviço")
    void notLedIsForbidden() {
        assertEquals(403, assertThrows(ResponseStatusException.class, () -> controller.add("SQ2", new AcompanhamentoDesignadosController.AddRequest("caio", null), request)).getStatusCode().value());
        assertEquals(403, assertThrows(ResponseStatusException.class, () -> controller.remove("SQ2", "caio", request)).getStatusCode().value());
        verify(service, never()).add(any(), any(), any(), any());
        verify(service, never()).remove(any(), any());
    }

    @Test
    @DisplayName("Quem lidera a squad designa e remove")
    void ledCanAddAndRemove() {
        when(service.add(any(), eq("caio"), any(), eq(ana))).thenReturn(view());
        when(service.remove(any(), eq("caio"))).thenReturn(view());

        assertEquals("SQ1", controller.add("SQ1", new AcompanhamentoDesignadosController.AddRequest("caio", null), request).getBody().squadId());
        assertEquals("SQ1", controller.remove("SQ1", "caio", request).getBody().squadId());
    }

    @Test
    @DisplayName("Squad sem projeto do Jira não aceita designado")
    void needsJiraProject() {
        when(squadRepository.findById("SQ1")).thenReturn(Optional.of(Squad.builder().id("SQ1").jiraProjectKey(null).build()));

        assertEquals(409, assertThrows(ResponseStatusException.class, () -> controller.add("SQ1", new AcompanhamentoDesignadosController.AddRequest("caio", null), request)).getStatusCode().value());
    }

    @Test
    @DisplayName("Qualquer pessoa logada consulta as squads que vê por designação")
    void acesso() {
        when(service.accessOf("ana")).thenReturn(List.of(new AcompanhamentoDesigneeService.Access("SQ9", "K9", "Nove", "Lia")));

        var resp = controller.acesso(request);

        assertEquals("no-store", resp.getHeaders().getCacheControl());
        assertEquals("SQ9", resp.getBody().designated().get(0).squadId());
    }
}

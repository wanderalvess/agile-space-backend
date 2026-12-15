package com.agilespace.backend.controller;

import com.agilespace.backend.security.JwtAuthenticationFilter;
import com.agilespace.backend.service.SquadAccessService;
import com.agilespace.backend.service.SquadCockpitService;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@DisplayName("SquadCockpitController - membro da squad lê; quem é de fora não chega no serviço")
class SquadCockpitControllerTest {

    SquadCockpitService service = mock(SquadCockpitService.class);
    SquadAccessService access = mock(SquadAccessService.class);
    SquadCockpitController controller = new SquadCockpitController(service, access);
    HttpServletRequest request = mock(HttpServletRequest.class);

    @BeforeEach
    void setup() {
        when(request.getAttribute(JwtAuthenticationFilter.ATTR_USER_ID)).thenReturn("u1");
        when(request.getAttribute(JwtAuthenticationFilter.ATTR_USER_ROLE)).thenReturn("USER");
    }

    @Test
    @DisplayName("Exige acesso de leitura à squad e entrega o cockpit do chamador")
    void readsWithSquadAccess() {
        SquadCockpitService.Cockpit expected = mock(SquadCockpitService.Cockpit.class);
        when(service.load(eq("sq"), eq("u1"), eq("USER"), any())).thenReturn(expected);

        assertSame(expected, controller.get("sq", request));
        verify(access).requireSquadReadAccess("sq", request);
    }

    @Test
    @DisplayName("Quem não é da squad recebe 403 e o serviço nem é chamado")
    void deniedStopsBeforeTheService() {
        doThrow(new ResponseStatusException(HttpStatus.FORBIDDEN)).when(access).requireSquadReadAccess("sq", request);

        assertThrows(ResponseStatusException.class, () -> controller.get("sq", request));
        verifyNoInteractions(service);
    }
}

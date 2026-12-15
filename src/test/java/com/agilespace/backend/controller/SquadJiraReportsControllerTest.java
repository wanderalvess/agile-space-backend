package com.agilespace.backend.controller;

import com.agilespace.backend.security.JwtAuthenticationFilter;
import com.agilespace.backend.service.SquadAccessService;
import com.agilespace.backend.service.SquadJiraReportsService;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class SquadJiraReportsControllerTest {

    private final SquadJiraReportsService reports = mock(SquadJiraReportsService.class);
    private final SquadAccessService access = mock(SquadAccessService.class);
    private final SquadJiraReportsController controller = new SquadJiraReportsController(reports, access);

    private MockHttpServletRequest request(String userId) {
        MockHttpServletRequest r = new MockHttpServletRequest();
        r.setAttribute(JwtAuthenticationFilter.ATTR_USER_ID, userId);
        return r;
    }

    @Test
    void confereAcessoASquadERepassaQuemChama() {
        MockHttpServletRequest r = request("u1");
        when(reports.velocity("s1", "u1", true)).thenReturn(Map.of("unit", "seconds"));
        assertEquals("seconds", controller.velocity("s1", true, r).get("unit"));
        verify(access).requireSquadReadAccess("s1", r);
    }

    @Test
    void quemNaoEDaSquadNaoChegaAoJira() {
        MockHttpServletRequest r = request("intruso");
        doThrow(new ResponseStatusException(HttpStatus.FORBIDDEN)).when(access).requireSquadReadAccess("s1", r);
        assertThrows(ResponseStatusException.class, () -> controller.sprintProgress("s1", 7, false, r));
        assertThrows(ResponseStatusException.class, () -> controller.cumulativeFlow("s1", null, false, r));
        assertThrows(ResponseStatusException.class, () -> controller.epic("s1", "A-1", false, r));
        verifyNoInteractions(reports);
    }
}

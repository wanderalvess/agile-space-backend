package com.agilespace.backend.scheduler;

import com.agilespace.backend.service.JiraHoursDigestService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.ZoneId;
import java.time.ZonedDateTime;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@DisplayName("JiraHoursDigestScheduler - horário configurável, só dia útil, uma vez por dia")
class JiraHoursDigestSchedulerTest {

    private static final ZoneId SP = ZoneId.of("America/Sao_Paulo");
    @Mock JiraHoursDigestService service;
    JiraHoursDigestScheduler scheduler;

    @BeforeEach
    void setup() {
        MockitoAnnotations.openMocks(this);
        scheduler = new JiraHoursDigestScheduler(service);
        ReflectionTestUtils.setField(scheduler, "enabled", true);
        ReflectionTestUtils.setField(scheduler, "time", "07:30");
        ReflectionTestUtils.setField(scheduler, "zone", "America/Sao_Paulo");
    }

    private static ZonedDateTime at(int day, int h, int m) { // dezembro/2026: dia 9 = quarta, 12 = sábado
        return ZonedDateTime.of(2026, 12, day, h, m, 0, 0, SP);
    }

    @Test
    @DisplayName("Antes do horário não roda; no horário roda uma vez só no dia")
    void runsOncePerDayAfterTime() {
        scheduler.tick(at(9, 7, 29));
        verify(service, never()).runForAllSquads(any(), any());
        scheduler.tick(at(9, 7, 30));
        scheduler.tick(at(9, 7, 31));
        scheduler.tick(at(9, 18, 0));
        verify(service, times(1)).runForAllSquads(any(), any());
        scheduler.tick(at(10, 7, 30)); // dia seguinte
        verify(service, times(2)).runForAllSquads(any(), any());
    }

    @Test
    @DisplayName("Horário configurável")
    void configurableTime() {
        ReflectionTestUtils.setField(scheduler, "time", "09:15");
        scheduler.tick(at(9, 8, 0));
        verify(service, never()).runForAllSquads(any(), any());
        scheduler.tick(at(9, 9, 15));
        verify(service, times(1)).runForAllSquads(any(), any());
    }

    @Test
    @DisplayName("Fim de semana não roda")
    void skipsWeekend() {
        scheduler.tick(at(12, 8, 0));
        verify(service, never()).runForAllSquads(any(), any());
    }

    @Test
    @DisplayName("Desligado por padrão não roda")
    void disabledDoesNothing() {
        ReflectionTestUtils.setField(scheduler, "enabled", false);
        scheduler.tick();
        verifyNoInteractions(service);
    }
}

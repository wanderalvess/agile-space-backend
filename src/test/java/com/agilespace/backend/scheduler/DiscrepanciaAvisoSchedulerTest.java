package com.agilespace.backend.scheduler;

import com.agilespace.backend.service.DiscrepanciaAvisoService;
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

@DisplayName("DiscrepanciaAvisoScheduler - flag e resiliência")
class DiscrepanciaAvisoSchedulerTest {

    @Mock DiscrepanciaAvisoService service;
    @Mock com.agilespace.backend.service.DiscrepanciaAvisoPessoalService pessoalService;
    DiscrepanciaAvisoScheduler scheduler;

    @BeforeEach
    void setup() {
        MockitoAnnotations.openMocks(this);
        scheduler = new DiscrepanciaAvisoScheduler(service, pessoalService);
        ReflectionTestUtils.setField(scheduler, "zone", "America/Sao_Paulo");
    }

    @Test
    @DisplayName("Desligado (padrão): não faz nada")
    void disabled() {
        ReflectionTestUtils.setField(scheduler, "enabled", false);
        scheduler.tick();
        verifyNoInteractions(service);
    }

    @Test
    @DisplayName("Ligado: delega ao serviço; exceção não escapa")
    void enabled() {
        ReflectionTestUtils.setField(scheduler, "enabled", true);
        when(service.rodar(any())).thenThrow(new IllegalStateException("x"));
        scheduler.tick();
        scheduler.tick(ZonedDateTime.of(2026, 12, 9, 8, 0, 0, 0, ZoneId.of("America/Sao_Paulo")));
        verify(service, times(2)).rodar(any());
        verify(pessoalService, times(2)).rodar(any());
    }
}

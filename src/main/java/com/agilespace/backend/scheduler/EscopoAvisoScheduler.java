package com.agilespace.backend.scheduler;

import com.agilespace.backend.service.EscopoAvisoService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.ZoneId;

/** De hora em hora, em dia útil, confere quais sprints cresceram (ver {@link EscopoAvisoService}). */
@Component
@RequiredArgsConstructor
@Slf4j
public class EscopoAvisoScheduler {

    private static final String ZONE = "America/Sao_Paulo";

    private final EscopoAvisoService service;

    @Value("${app.escopo-aviso.enabled:true}")
    private boolean enabled;

    @Scheduled(cron = "0 20 9-18 * * MON-FRI", zone = ZONE)
    public void tick() {
        if (!enabled) return;
        try {
            service.rodar(LocalDate.now(ZoneId.of(ZONE)));
        } catch (RuntimeException e) {
            log.error("[escopo-aviso] falha geral: {}", e.getClass().getSimpleName());
        }
    }
}

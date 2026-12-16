package com.agilespace.backend.scheduler;

import com.agilespace.backend.service.DiscrepanciaAvisoPessoalService;
import com.agilespace.backend.service.DiscrepanciaAvisoService;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.ZoneId;
import java.time.ZonedDateTime;

/**
 * Confere a cada minuto quais squads tem o aviso de discrepancias ligado e na hora de enviar (a frequencia e o horario
 * sao de cada squad; ver {@link DiscrepanciaAvisoService#rodar}). Desligado por padrao: {@code app.discrepancias-aviso.enabled}.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class DiscrepanciaAvisoScheduler {

    private final DiscrepanciaAvisoService service;
    private final DiscrepanciaAvisoPessoalService pessoalService;

    @Value("${app.discrepancias-aviso.enabled:false}")
    private boolean enabled;

    @Value("${app.discrepancias-aviso.zone:America/Sao_Paulo}")
    private String zone;

    @PostConstruct
    void logStatus() {
        log.info("[discrepancias-aviso] {} ({})", enabled ? "ATIVO" : "desligado", zone);
    }

    @Scheduled(cron = "0 * * * * *")
    public void tick() {
        if (!enabled) return;
        tick(ZonedDateTime.now(ZoneId.of(zone)));
    }

    void tick(ZonedDateTime now) {
        try {
            service.rodar(now);
        } catch (Exception e) {
            log.error("[discrepancias-aviso] falha geral: {}", e.getClass().getSimpleName());
        }
        try {
            pessoalService.rodar(now);
        } catch (Exception e) {
            log.error("[discrepancias-aviso-pessoal] falha geral: {}", e.getClass().getSimpleName());
        }
    }
}

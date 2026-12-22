package com.agilespace.backend.scheduler;

import com.agilespace.backend.service.RetrospectivaDoAnoAvisoService;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDate;

/**
 * De hora em hora, em dia útil das 9h às 17h, convida quem ainda não recebeu o resumo do ano. Fora de 15/12 a 5/1 não
 * faz nada, e cada pessoa recebe uma vez só (ver {@link RetrospectivaDoAnoAvisoService#avisar}).
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class RetrospectivaDoAnoScheduler {

    private final RetrospectivaDoAnoAvisoService service;

    @Value("${app.retrospectiva-ano-aviso.enabled:true}")
    private boolean enabled;

    @PostConstruct
    void logStatus() {
        log.info("[retrospectiva-ano] {}", enabled ? "ATIVO" : "desligado");
    }

    @Scheduled(cron = "0 5 9-17 * * MON-FRI", zone = "America/Sao_Paulo")
    public void tick() {
        if (!enabled) return;
        try {
            service.avisar(LocalDate.now(RetrospectivaDoAnoAvisoService.ZONE));
        } catch (Exception e) {
            log.error("[retrospectiva-ano] falha geral: {}", e.getClass().getSimpleName());
        }
    }
}

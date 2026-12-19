package com.agilespace.backend.scheduler;

import com.agilespace.backend.service.AcoesAvisoService;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.ZonedDateTime;

/**
 * Confere a cada minuto quais squads têm o aviso das ações da sprint ligado e já passaram da hora (ver
 * {@link AcoesAvisoService#rodar}). Cada squad nasce desligada; {@code app.acoes-aviso.enabled} pausa o portal inteiro.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class AcoesAvisoScheduler {

    private final AcoesAvisoService service;

    @Value("${app.acoes-aviso.enabled:true}")
    private boolean enabled;

    @PostConstruct
    void logStatus() {
        log.info("[acoes-aviso] {}", enabled ? "ATIVO" : "desligado");
    }

    @Scheduled(cron = "0 * * * * *")
    public void tick() {
        if (!enabled) return;
        try {
            service.rodar(ZonedDateTime.now(AcoesAvisoService.ZONE));
        } catch (Exception e) {
            log.error("[acoes-aviso] falha geral: {}", e.getClass().getSimpleName());
        }
    }
}

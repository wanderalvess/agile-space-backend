package com.agilespace.backend.scheduler;

import com.agilespace.backend.service.NotaLembreteService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;

/** Confere a cada minuto os lembretes de nota que já chegaram na hora (ver {@link NotaLembreteService#rodar}). */
@Component
@RequiredArgsConstructor
@Slf4j
public class NotaLembreteScheduler {

    private final NotaLembreteService service;

    @Scheduled(cron = "0 * * * * *")
    public void tick() {
        try {
            service.rodar(LocalDateTime.now(NotaLembreteService.ZONE));
        } catch (Exception e) {
            log.error("[nota-lembrete] falha geral: {}", e.getClass().getSimpleName());
        }
    }
}

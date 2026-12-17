package com.agilespace.backend.scheduler;

import com.agilespace.backend.service.PersonalAlertService;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.ZoneId;
import java.time.ZonedDateTime;

/**
 * Dispara os avisos pessoais (lembrete de horas, itens parados, resumo semanal) no horário que cada pessoa escolheu.
 * Confere a cada minuto. Ligado por padrão porque cada aviso é opt-in por pessoa (nasce desligado): sem ninguém ter
 * ligado nada, não faz nada. {@code app.aviso-pessoal.enabled=false} desliga tudo.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class PersonalAlertScheduler {

    private final PersonalAlertService service;

    @Value("${app.aviso-pessoal.enabled:true}")
    private boolean enabled;

    @PostConstruct
    void logStatus() {
        log.info("[aviso-pessoal] {}", enabled ? "ATIVO (cada pessoa liga o que quer)" : "desligado");
    }

    @Scheduled(cron = "0 * * * * *")
    public void tick() {
        if (!enabled) return;
        tick(ZonedDateTime.now(ZoneId.of("America/Sao_Paulo")));
    }

    void tick(ZonedDateTime now) {
        try {
            service.rodar(now);
        } catch (Exception e) {
            log.error("[aviso-pessoal] falha geral: {}", e.getClass().getSimpleName());
        }
    }
}

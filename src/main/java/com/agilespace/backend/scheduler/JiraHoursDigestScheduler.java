package com.agilespace.backend.scheduler;

import com.agilespace.backend.service.JiraHoursDigestService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import jakarta.annotation.PostConstruct;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeParseException;

/**
 * Dispara o aviso diário de horas do Jira (ver {@link JiraHoursDigestService}) uma vez por dia útil, a partir do
 * horário configurado ({@code app.jira-hours-digest.time}, padrão 07:30, no fuso {@code app.jira-hours-digest.zone}).
 *
 * <p>Confere a cada minuto em vez de usar cron fixo, para o horário ser configurável por variável de ambiente e para
 * recuperar o dia se o backend reiniciar depois do horário; o aviso é deduplicado por squad e dia, então rodar de novo
 * não repete notificação. Desligado por padrão: passa a agir sozinho com o token de quem sincroniza cada squad.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class JiraHoursDigestScheduler {

    private final JiraHoursDigestService service;

    @Value("${app.jira-hours-digest.enabled:false}")
    private boolean enabled;

    @Value("${app.jira-hours-digest.time:07:30}")
    private String time;

    @Value("${app.jira-hours-digest.zone:America/Sao_Paulo}")
    private String zone;

    private volatile LocalDate lastRunDay;

    @PostConstruct
    void logStatus() {
        log.info("[jira-hours-digest] {} (horário {} {})", enabled ? "ATIVO" : "desligado", time, zone);
    }

    @Scheduled(cron = "0 * * * * *")
    public void tick() {
        if (!enabled) return;
        ZoneId z = ZoneId.of(zone);
        tick(ZonedDateTime.now(z));
    }

    void tick(ZonedDateTime now) {
        LocalDate today = now.toLocalDate();
        if (!JiraHoursDigestService.isBusinessDay(today)) return;
        if (today.equals(lastRunDay)) return;
        if (now.toLocalTime().isBefore(parseTime())) return;
        lastRunDay = today;
        try {
            service.runForAllSquads(today, now.getZone());
        } catch (Exception e) {
            log.error("[jira-hours-digest] falha geral: {}", e.getMessage());
        }
    }

    private LocalTime parseTime() {
        try {
            return LocalTime.parse(time.trim());
        } catch (DateTimeParseException e) {
            log.warn("[jira-hours-digest] horário inválido '{}', usando 07:30", time);
            return LocalTime.of(7, 30);
        }
    }
}

package com.agilespace.backend.service;

import com.agilespace.backend.domain.Notification;
import com.agilespace.backend.domain.Squad;
import com.agilespace.backend.repository.SquadIssueSnapshotRepository;
import com.agilespace.backend.repository.SquadRepository;
import com.agilespace.backend.service.SquadSprintPhotoService.SprintChange;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/**
 * Avisa a liderança, no sino, quando a sprint cresce depois do início: entraram itens e o total de horas subiu
 * {@value #DEGRAU}% ou mais sobre a foto do início. Um aviso por degrau (10%, 20%, 30%...), para não repetir todo dia a
 * mesma coisa. Cada pessoa pode desligar em Meu espaço › Notificações.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class EscopoAvisoService {

    static final String DEDUPE = "ESCOPO_CRESCEU:";
    static final int DEGRAU = 10;

    private final SquadRepository squadRepository;
    private final SquadIssueSnapshotRepository issues;
    private final SquadSprintPhotoService photos;
    private final SquadCalendarService calendarService;
    private final SquadHoursService squadHoursService;
    private final NotificationService notificationService;

    public int rodar(LocalDate today) {
        int n = 0;
        for (Squad squad : squadRepository.findAll()) {
            try {
                if (avisar(squad, today)) n++;
            } catch (RuntimeException e) {
                log.warn("[escopo-aviso] squad {}: falhou: {}", squad.getId(), e.getClass().getSimpleName());
            }
        }
        return n;
    }

    boolean avisar(Squad squad, LocalDate today) {
        String sprint = squad.getActiveSprintId();
        if (sprint == null || sprint.isBlank()) return false;
        if (calendarService.forSquad(squad.getId(), today, today).isHoliday(today)) return false;
        Optional<SprintChange> c = photos.compare(squad.getId(), sprint, true, issues.findBySquadIdAndSprintId(squad.getId(), sprint))
                .map(SquadSprintPhotoService::summarize);
        if (c.isEmpty() || degrau(c.get()) == 0) return false;
        Set<String> leaders = squadHoursService.leadershipUserIds(squad);
        if (leaders.isEmpty()) return false;
        Set<String> sent = notificationService.notifyUsers(leaders,
                new NotificationService.Draft(Notification.REMINDER, "A sprint cresceu depois do início", texto(c.get()),
                        "/squad/metricas?squadId=" + java.net.URLEncoder.encode(squad.getId(), java.nio.charset.StandardCharsets.UTF_8),
                        null, squad.getId(), DEDUPE + squad.getId() + ":" + sprint + ":" + degrau(c.get())),
                UserSignalService.NOTIFICATION);
        return !sent.isEmpty();
    }

    /** 0 = não avisa; senão o degrau de 10% em que a sprint está (10, 20, 30...). */
    static int degrau(SprintChange c) {
        if (c.growthPct() == null || c.addedCount() == 0 || c.growthPct() < DEGRAU) return 0;
        return (int) (c.growthPct() / DEGRAU) * DEGRAU;
    }

    static String texto(SprintChange c) {
        return (c.addedCount() == 1 ? "Entrou 1 item" : "Entraram " + c.addedCount() + " itens") + " (" + h(c.addedSec())
                + "). O total foi de " + h(c.startSec()) + " para " + h(c.endSec()) + ", " + Math.round(c.growthPct()) + "% a mais.";
    }

    private static String h(long sec) {
        String s = String.format(Locale.forLanguageTag("pt-BR"), "%.1f", sec / 3600.0);
        return (s.endsWith(",0") ? s.substring(0, s.length() - 2) : s) + " h";
    }
}

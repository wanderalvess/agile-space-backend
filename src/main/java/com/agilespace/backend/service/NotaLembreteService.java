package com.agilespace.backend.service;

import com.agilespace.backend.domain.Notification;
import com.agilespace.backend.domain.UserStickyNote;
import com.agilespace.backend.repository.UserStickyNoteRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;

/** Lembrete de nota: no horário que a pessoa marcou, um aviso no sino dela. Sai uma vez por horário marcado. */
@Service
@RequiredArgsConstructor
@Slf4j
public class NotaLembreteService {

    public static final ZoneId ZONE = ZoneId.of("America/Sao_Paulo");
    static final int LOTE = 200;
    static final String LINK = "/workspace?aba=notas";

    private final UserStickyNoteRepository repository;
    private final NotificationService notificationService;

    /** {@code agora}: hora de São Paulo, a mesma em que a pessoa marcou. */
    public int rodar(LocalDateTime agora) {
        int n = 0;
        for (UserStickyNote nota : repository.findLembretesVencidos(agora, PageRequest.of(0, LOTE))) {
            try {
                // Marca antes de avisar, e só se ainda estiver pendente: melhor perder um aviso do que repetir a cada minuto.
                if (repository.marcarLembreteEnviado(nota.getId(), nota.getReminderAt(), LocalDateTime.now()) == 0) continue;
                notificationService.notifyUsers(List.of(nota.getUserId()),
                        new NotificationService.Draft(Notification.REMINDER, "Lembrete de nota", texto(nota), LINK, null, null,
                                "NOTA_LEMBRETE:" + nota.getId() + ":" + nota.getReminderAt()),
                        UserSignalService.NOTIFICATION);
                n++;
            } catch (RuntimeException e) {
                log.error("[nota-lembrete] falhou: {}", e.getClass().getSimpleName());
            }
        }
        return n;
    }

    static String texto(UserStickyNote nota) {
        String t = nota.getTitle() != null && !nota.getTitle().isBlank() ? nota.getTitle() : nota.getContent();
        t = t == null ? "" : t.strip().lines().findFirst().orElse("").strip();
        if (t.isEmpty()) return "Você pediu para lembrar de uma nota.";
        return t.length() > 160 ? t.substring(0, 159) + "…" : t;
    }
}

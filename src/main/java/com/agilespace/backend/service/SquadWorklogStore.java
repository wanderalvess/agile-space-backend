package com.agilespace.backend.service;

import com.agilespace.backend.domain.SquadWorklogDay;
import com.agilespace.backend.domain.SquadWorklogSync;
import com.agilespace.backend.repository.SquadWorklogDayRepository;
import com.agilespace.backend.repository.SquadWorklogSyncRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/**
 * Grava as horas lidas do Jira. Fica separada de {@link SquadHoursService} para a leitura do Jira (lenta) acontecer
 * fora de transação e só a troca dos dados da janela ser atômica: ninguém lê a janela pela metade.
 */
@Service
@RequiredArgsConstructor
public class SquadWorklogStore {

    private final SquadWorklogDayRepository dayRepository;
    private final SquadWorklogSyncRepository syncRepository;

    /** Avisa o cache do cockpit; opcional em testes. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private org.springframework.context.ApplicationEventPublisher events;

    /** Troca tudo o que a squad tem entre {@code from} e {@code to} pelas linhas lidas e marca a leitura como boa. */
    @Transactional
    public void replaceWindow(String squadId, LocalDate from, LocalDate to, List<SquadHoursService.WorklogRow> rows, LocalDateTime now) {
        dayRepository.deleteBySquadIdAndWorkDayBetween(squadId, from, to);
        dayRepository.flush();
        dayRepository.saveAll(rows.stream().map(r -> SquadWorklogDay.builder()
                .squadId(squadId).workDay(r.day()).authorId(r.authorId()).authorName(r.authorName())
                .issueKey(r.issueKey()).issueType(r.issueType()).seconds(r.seconds()).build()).toList());
        SquadWorklogSync sync = syncRepository.findById(squadId).orElseGet(() -> SquadWorklogSync.builder().squadId(squadId).build());
        sync.setSyncedAt(now);
        sync.setWindowFrom(from);
        sync.setWindowTo(to);
        sync.setLastAttemptAt(now);
        sync.setStatus(SquadWorklogSync.OK);
        sync.setError(null);
        syncRepository.save(sync);
        if (events != null) events.publishEvent(new SquadDadosMudaram(squadId));
    }

    /** Registra a tentativa que falhou sem apagar o dado da última leitura boa. */
    @Transactional
    public void markFailure(String squadId, LocalDateTime now, String message) {
        SquadWorklogSync sync = syncRepository.findById(squadId).orElseGet(() -> SquadWorklogSync.builder().squadId(squadId).build());
        sync.setLastAttemptAt(now);
        sync.setStatus(SquadWorklogSync.ERROR);
        sync.setError(message == null ? null : message.substring(0, Math.min(500, message.length())));
        syncRepository.save(sync);
    }
}

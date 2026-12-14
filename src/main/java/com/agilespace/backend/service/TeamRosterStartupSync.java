package com.agilespace.backend.service;

import com.agilespace.backend.domain.Squad;
import com.agilespace.backend.repository.SquadRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Na subida, alinha o roster de cada squad ao cadastro do projeto ({@link TeamRosterSync#reconcile}): cria a linha de
 * horas de quem está no cadastro sem ela e põe no roster o papel do cadastro. É idempotente (na segunda subida não muda
 * nada) e cada squad roda na sua transação: uma squad com problema não impede as outras. Desligável com
 * {@code app.team-roster.sync-on-startup=false}.
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.team-roster.sync-on-startup", havingValue = "true", matchIfMissing = true)
public class TeamRosterStartupSync {

    private final SquadRepository squadRepository;
    private final TeamRosterSync teamRosterSync;
    private final PlatformTransactionManager transactionManager;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private CargoService cargoService;

    @EventListener(ApplicationReadyEvent.class)
    public void onReady() {
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        if (cargoService != null) cargoService.drainChanges();
        int created = 0, aligned = 0, failed = 0;
        for (Squad squad : squadRepository.findAll()) {
            try {
                TeamRosterSync.Result r = tx.execute(s -> teamRosterSync.reconcile(squad.getId()));
                if (r != null) { created += r.created(); aligned += r.roleAligned(); }
            } catch (RuntimeException e) {
                failed++;
                log.warn("[equipe] squad {}: roster não alinhado na subida: {}", squad.getId(), e.getMessage());
            }
        }
        log.info("[equipe] roster x cadastro na subida: {} linha(s) de horas criada(s), {} papel(is) alinhado(s), {} squad(s) com erro",
                created, aligned, failed);
        if (cargoService != null) {
            try {
                tx.execute(s -> cargoService.recomputeAll());
                // Conta os cargos trocados em toda a subida (squad a squad e na passada final), não só na última passada.
                log.info("[equipe] cargo pelo papel na subida: {} conta(s) com o cargo atualizado", cargoService.drainChanges());
            } catch (RuntimeException e) {
                log.warn("[equipe] cargo pelo papel não recalculado na subida: {}", e.getMessage());
            }
        }
    }
}

package com.agilespace.backend.repository;

import com.agilespace.backend.domain.JiraPublishJob;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;

@Repository
public interface JiraPublishJobRepository extends JpaRepository<JiraPublishJob, String> {
    List<JiraPublishJob> findByRoomIdOrderByCreatedAtDesc(String roomId);
    List<JiraPublishJob> findByRoomIdAndIssueIdOrderByCreatedAtDesc(String roomId, String issueId);
    /** Fila da squad inteira (todas as salas), mais recentes primeiro; o serviço limita pelo Pageable. */
    List<JiraPublishJob> findBySquadIdIgnoreCaseOrderByCreatedAtDesc(String squadId, org.springframework.data.domain.Pageable pageable);

    /**
     * Toma o envio para executar: só um pedido consegue. Dois "Tentar novamente" quase juntos liam o mesmo estado e
     * criavam as sub-tarefas em dobro no Jira. `before` só deixa tomar um envio sem sinal de vida desde então.
     */
    @Transactional
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update JiraPublishJob j set j.status = 'RUNNING', j.updatedAt = :now "
            + "where j.id = :id and j.status in :from and (j.updatedAt is null or j.updatedAt <= :before)")
    int claim(@Param("id") String id, @Param("from") Collection<String> from, @Param("before") LocalDateTime before, @Param("now") LocalDateTime now);

    /** Sinal de vida entre os passos, para um envio longo não parecer travado. */
    @Transactional
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update JiraPublishJob j set j.updatedAt = :now where j.id = :id")
    int touch(@Param("id") String id, @Param("now") LocalDateTime now);
}

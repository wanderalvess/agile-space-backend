package com.agilespace.backend.repository;

import com.agilespace.backend.domain.SupportChatWebhook;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;

@Repository
public interface SupportChatWebhookRepository extends JpaRepository<SupportChatWebhook, String> {

    /** Só o resultado do envio: um save da linha inteira traria de volta um webhook removido enquanto a mensagem saía. */
    @Transactional
    @Modifying
    @Query("update SupportChatWebhook w set w.lastError = :error, w.lastErrorAt = :at where w.id = :id")
    int recordResult(@Param("id") String id, @Param("error") String error, @Param("at") LocalDateTime at);
}

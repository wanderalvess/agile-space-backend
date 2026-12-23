package com.agilespace.backend.repository;

import com.agilespace.backend.domain.UserStickyNote;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import java.util.List;

@Repository
public interface UserStickyNoteRepository extends JpaRepository<UserStickyNote, String> {
    long countByUserId(String userId);
    List<UserStickyNote> findByUserIdOrderByUpdatedAtDesc(String userId);

    @org.springframework.data.jpa.repository.Query("SELECT n FROM UserStickyNote n WHERE n.reminderAt <= :agora "
            + "AND n.reminderSentAt IS NULL AND n.archived = false ORDER BY n.reminderAt ASC")
    List<UserStickyNote> findLembretesVencidos(@org.springframework.data.repository.query.Param("agora") java.time.LocalDateTime agora,
                                               org.springframework.data.domain.Pageable pageable);

    /** 0 quando outro já marcou ou a pessoa trocou o horário nesse meio-tempo. */
    @org.springframework.transaction.annotation.Transactional
    @org.springframework.data.jpa.repository.Modifying
    @org.springframework.data.jpa.repository.Query("UPDATE UserStickyNote n SET n.reminderSentAt = :quando "
            + "WHERE n.id = :id AND n.reminderAt = :horario AND n.reminderSentAt IS NULL")
    int marcarLembreteEnviado(@org.springframework.data.repository.query.Param("id") String id,
                              @org.springframework.data.repository.query.Param("horario") java.time.LocalDateTime horario,
                              @org.springframework.data.repository.query.Param("quando") java.time.LocalDateTime quando);
}

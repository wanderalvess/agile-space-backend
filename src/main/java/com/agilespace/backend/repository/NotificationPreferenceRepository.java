package com.agilespace.backend.repository;

import com.agilespace.backend.domain.NotificationPreference;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;

@Repository
public interface NotificationPreferenceRepository extends JpaRepository<NotificationPreference, NotificationPreference.Pk> {

    List<NotificationPreference> findByUserId(String userId);

    /** Quem, entre os destinatarios, desligou este tipo. */
    @Query("SELECT p.userId FROM NotificationPreference p WHERE p.tipo = :tipo AND p.ativo = false AND p.userId IN :userIds")
    List<String> findUserIdsWithDisabled(@Param("tipo") String tipo, @Param("userIds") Collection<String> userIds);
}

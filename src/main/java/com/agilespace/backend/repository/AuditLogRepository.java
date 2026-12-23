package com.agilespace.backend.repository;

import com.agilespace.backend.domain.AuditLog;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import java.util.List;

@Repository
public interface AuditLogRepository extends JpaRepository<AuditLog, String> {
    List<AuditLog> findByOrderByCreatedAtDesc();

    /** Última linha de um conjunto de ações com exatamente este detalhe (ex.: esta conta foi desativada ou reativada por último?). */
    java.util.Optional<AuditLog> findFirstByActionInAndDetailsOrderByCreatedAtDesc(java.util.Collection<String> actions, String details);
    List<AuditLog> findTop2000ByOrderByCreatedAtDesc();
}

package com.agilespace.backend.repository;

import com.agilespace.backend.domain.AuditLog;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import java.util.List;

@Repository
public interface AuditLogRepository extends JpaRepository<AuditLog, String> {
    List<AuditLog> findByOrderByCreatedAtDesc();

    List<AuditLog> findTop2000ByOrderByCreatedAtDesc();
}

package com.agilespace.backend.repository;

import com.agilespace.backend.domain.AcoesAvisoConfig;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface AcoesAvisoConfigRepository extends JpaRepository<AcoesAvisoConfig, String> {
    List<AcoesAvisoConfig> findByAtivoTrue();
}

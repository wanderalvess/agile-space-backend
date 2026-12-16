package com.agilespace.backend.repository;

import com.agilespace.backend.domain.DiscrepanciaAvisoConfig;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface DiscrepanciaAvisoConfigRepository extends JpaRepository<DiscrepanciaAvisoConfig, String> {
    List<DiscrepanciaAvisoConfig> findByAtivoTrue();
}

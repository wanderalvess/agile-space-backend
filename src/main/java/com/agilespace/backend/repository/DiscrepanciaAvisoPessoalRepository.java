package com.agilespace.backend.repository;

import com.agilespace.backend.domain.DiscrepanciaAvisoPessoal;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface DiscrepanciaAvisoPessoalRepository extends JpaRepository<DiscrepanciaAvisoPessoal, DiscrepanciaAvisoPessoal.Pk> {
    List<DiscrepanciaAvisoPessoal> findByAtivoTrue();

    Optional<DiscrepanciaAvisoPessoal> findBySquadIdAndUserId(String squadId, String userId);

    /** Pessoas da squad que ligaram o panorama da squad no proprio aviso (nao recebem o aviso da squad em duplicidade). */
    List<DiscrepanciaAvisoPessoal> findBySquadIdAndAtivoTrueAndEscopo(String squadId, String escopo);
}

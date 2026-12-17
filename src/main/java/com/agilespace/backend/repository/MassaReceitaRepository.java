package com.agilespace.backend.repository;

import com.agilespace.backend.domain.MassaReceita;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface MassaReceitaRepository extends JpaRepository<MassaReceita, String> {

    List<MassaReceita> findBySquadIdOrderByNomeAsc(String squadId);

    Optional<MassaReceita> findByIdAndSquadId(String id, String squadId);

    boolean existsBySquadIdAndNomeIgnoreCase(String squadId, String nome);

    long countBySquadId(String squadId);
}

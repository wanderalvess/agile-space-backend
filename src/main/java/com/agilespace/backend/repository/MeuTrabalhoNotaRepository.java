package com.agilespace.backend.repository;

import com.agilespace.backend.domain.MeuTrabalhoNota;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

@Repository
public interface MeuTrabalhoNotaRepository extends JpaRepository<MeuTrabalhoNota, Long> {

    List<MeuTrabalhoNota> findByUserIdAndIssueKeyIn(String userId, Collection<String> keys);

    Optional<MeuTrabalhoNota> findByUserIdAndIssueKey(String userId, String issueKey);
}

package com.agilespace.backend.repository;

import com.agilespace.backend.domain.MeuTrabalhoManual;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

@Repository
public interface MeuTrabalhoManualRepository extends JpaRepository<MeuTrabalhoManual, Long> {

    List<MeuTrabalhoManual> findByUserIdAndDataBetween(String userId, LocalDate de, LocalDate ate);

    Optional<MeuTrabalhoManual> findByUserIdAndNumero(String userId, Integer numero);

    @Query("select coalesce(max(m.numero), 0) from MeuTrabalhoManual m where m.userId = :userId")
    int maxNumero(@Param("userId") String userId);
}

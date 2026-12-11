package com.agilespace.backend.repository;

import com.agilespace.backend.domain.SquadWorklogDay;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.time.LocalDate;
import java.util.List;

@Repository
public interface SquadWorklogDayRepository extends JpaRepository<SquadWorklogDay, Long> {

    List<SquadWorklogDay> findBySquadIdAndWorkDayBetween(String squadId, LocalDate from, LocalDate to);

    long deleteBySquadIdAndWorkDayBetween(String squadId, LocalDate from, LocalDate to);
}

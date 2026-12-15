package com.agilespace.backend.repository;

import com.agilespace.backend.domain.SquadHoliday;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface SquadHolidayRepository extends JpaRepository<SquadHoliday, String> {
    List<SquadHoliday> findBySquadIdOrderByDayAsc(String squadId);
    Optional<SquadHoliday> findByIdAndSquadId(String id, String squadId);
}

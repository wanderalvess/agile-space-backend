package com.agilespace.backend.repository;

import com.agilespace.backend.domain.PersonalAlert;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface PersonalAlertRepository extends JpaRepository<PersonalAlert, Long> {

    List<PersonalAlert> findByUserId(String userId);

    Optional<PersonalAlert> findByUserIdAndTipo(String userId, String tipo);

    List<PersonalAlert> findByAtivoTrue();
}

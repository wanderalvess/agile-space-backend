package com.agilespace.backend.repository;

import com.agilespace.backend.domain.Survey;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface SurveyRepository extends JpaRepository<Survey, String> {
    List<Survey> findByCreatorIdOrderByCreatedAtDesc(String creatorId);
}

package com.agilespace.backend.repository;

import com.agilespace.backend.domain.SurveyResponse;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface SurveyResponseRepository extends JpaRepository<SurveyResponse, String> {
    List<SurveyResponse> findBySurveyId(String surveyId);
    long countBySurveyId(String surveyId);
    boolean existsBySurveyIdAndRespondentId(String surveyId, String respondentId);
}

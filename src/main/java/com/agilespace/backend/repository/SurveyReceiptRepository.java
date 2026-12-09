package com.agilespace.backend.repository;

import com.agilespace.backend.domain.SurveyReceipt;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface SurveyReceiptRepository extends JpaRepository<SurveyReceipt, String> {
}

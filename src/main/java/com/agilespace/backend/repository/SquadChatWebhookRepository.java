package com.agilespace.backend.repository;

import com.agilespace.backend.domain.SquadChatWebhook;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface SquadChatWebhookRepository extends JpaRepository<SquadChatWebhook, String> {
}

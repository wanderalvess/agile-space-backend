package com.agilespace.backend.repository;

import com.agilespace.backend.domain.UserChatWebhook;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface UserChatWebhookRepository extends JpaRepository<UserChatWebhook, String> {
}

package com.agilespace.backend.domain;

import com.agilespace.backend.security.CryptoConverter;
import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDateTime;

/** Webhook do Google Chat de uma pessoa (ver V119). A URL leva key e token: e segredo, fica criptografada. */
@Entity
@Table(name = "user_chat_webhook")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class UserChatWebhook {

    @Id
    @Column(name = "user_id")
    private String userId;

    @Convert(converter = CryptoConverter.class)
    @Column(name = "webhook_url", nullable = false, columnDefinition = "TEXT")
    private String webhookUrl;

    @Column(name = "space_hint", length = 20)
    private String spaceHint;

    @Column(name = "configured_at")
    private LocalDateTime configuredAt;

    @Column(name = "last_error", length = 300)
    private String lastError;

    @Column(name = "last_error_at")
    private LocalDateTime lastErrorAt;
}

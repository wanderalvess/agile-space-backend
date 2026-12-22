package com.agilespace.backend.domain;

import com.agilespace.backend.security.CryptoConverter;
import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDateTime;

/** Webhook do Google Chat da equipe de suporte (ver V126), uma linha só. A URL leva key e token: é segredo, fica criptografada. */
@Entity
@Table(name = "support_chat_webhook")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class SupportChatWebhook {

    @Id
    private String id;

    @Convert(converter = CryptoConverter.class)
    @Column(name = "webhook_url", nullable = false, columnDefinition = "TEXT")
    private String webhookUrl;

    @Column(name = "space_hint", length = 20)
    private String spaceHint;

    @Column(name = "configured_by")
    private String configuredBy;

    @Column(name = "configured_at")
    private LocalDateTime configuredAt;

    @Column(name = "last_error", length = 300)
    private String lastError;

    @Column(name = "last_error_at")
    private LocalDateTime lastErrorAt;
}

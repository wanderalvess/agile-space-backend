package com.agilespace.backend.domain;

import com.agilespace.backend.security.CryptoConverter;
import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * Webhook de entrada do Google Chat de uma squad (ver V108). A URL leva {@code key} e {@code token}: é segredo, fica
 * criptografada no banco e nunca sai inteira pela API.
 */
@Entity
@Table(name = "squad_chat_webhook")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class SquadChatWebhook {

    @Id
    @Column(name = "squad_id")
    private String squadId;

    @Convert(converter = CryptoConverter.class)
    @Column(name = "webhook_url", nullable = false, columnDefinition = "TEXT")
    private String webhookUrl;

    /** Final do id do espaço (não é segredo), para a tela mostrar qual espaço está ligado. */
    @Column(name = "space_hint", length = 20)
    private String spaceHint;

    @Column(name = "configured_by")
    private String configuredBy;

    @Column(name = "configured_at")
    private LocalDateTime configuredAt;

    @Column(name = "last_digest_day")
    private LocalDate lastDigestDay;

    @Column(name = "last_risk_key", length = 100)
    private String lastRiskKey;

    @Column(name = "last_error", length = 300)
    private String lastError;

    @Column(name = "last_error_at")
    private LocalDateTime lastErrorAt;
}

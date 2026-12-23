package com.agilespace.backend.domain;

import jakarta.persistence.*;
import lombok.*;
import java.time.LocalDateTime;

@Entity
@Table(name = "user_quick_links")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class UserQuickLink {

    @Id
    private String id;

    @Column(name = "user_id", nullable = false)
    private String userId;

    @Column(nullable = false)
    private String title;

    @Column(nullable = false, length = 2048)
    private String url;

    // Ícone e cor escolhidos na tela (chaves livres do frontend); opcionais.
    @Column(name = "icon_type", length = 32)
    private String iconType;

    @Column(length = 160)
    private String color;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    /** Quantas vezes a pessoa usou; quem conta é o servidor. */
    @Column(name = "use_count", nullable = false)
    private int useCount;

    @Column(name = "last_used_at")
    private LocalDateTime lastUsedAt;
}

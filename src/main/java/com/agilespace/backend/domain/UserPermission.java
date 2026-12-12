package com.agilespace.backend.domain;

import jakarta.persistence.*;
import lombok.*;

import java.io.Serializable;
import java.time.LocalDateTime;

/** Permissão por conta, dada por um administrador (ver {@link com.agilespace.backend.service.UserPermissionService}). */
@Entity
@Table(name = "user_permissions")
@IdClass(UserPermission.Key.class)
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class UserPermission {

    @Id
    @Column(name = "user_id")
    private String userId;

    @Id
    @Column(name = "permission", length = 50)
    private String permission;

    @Column(name = "granted_by")
    private String grantedBy;

    @Column(name = "granted_at", nullable = false)
    private LocalDateTime grantedAt;

    @Getter
    @Setter
    @NoArgsConstructor
    @AllArgsConstructor
    @EqualsAndHashCode
    public static class Key implements Serializable {
        private String userId;
        private String permission;
    }
}

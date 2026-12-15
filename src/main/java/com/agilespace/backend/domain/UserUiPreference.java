package com.agilespace.backend.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.io.Serializable;
import java.time.Instant;

/** Preferência de tela de uma pessoa (ex.: quais painéis aparecem no Resumo da squad). O valor é um JSON pequeno. */
@Entity
@Table(name = "user_ui_preferences")
@IdClass(UserUiPreference.Key.class)
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class UserUiPreference {

    @Id
    @Column(name = "user_id")
    private String userId;

    @Id
    @Column(name = "pref_key", length = 80)
    private String prefKey;

    @Column(name = "pref_value", nullable = false, columnDefinition = "TEXT")
    private String prefValue;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Getter
    @Setter
    @NoArgsConstructor
    @AllArgsConstructor
    @EqualsAndHashCode
    public static class Key implements Serializable {
        private String userId;
        private String prefKey;
    }
}

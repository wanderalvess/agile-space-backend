package com.agilespace.backend.domain;

import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

/** Atalho ou snippet da biblioteca da squad (V128): a liderança mantém, a squad inteira usa. */
@Entity
@Table(name = "squad_library_items")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class SquadLibraryItem {

    @Id
    @Column(length = 36)
    private String id;

    @Column(name = "squad_id", nullable = false)
    private String squadId;

    @Column(nullable = false, length = 20)
    private String kind; // ATALHO, SNIPPET

    @Column(nullable = false)
    private String title;

    @Column(length = 500)
    private String description;

    @Column(length = 2048)
    private String url;

    @Column(columnDefinition = "TEXT")
    private String content;

    @Column(length = 64)
    private String language;

    @JsonIgnore
    @Column(name = "created_by")
    private String createdBy;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;
}

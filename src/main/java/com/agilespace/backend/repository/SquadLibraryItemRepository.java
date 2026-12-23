package com.agilespace.backend.repository;

import com.agilespace.backend.domain.SquadLibraryItem;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface SquadLibraryItemRepository extends JpaRepository<SquadLibraryItem, String> {
    List<SquadLibraryItem> findBySquadIdIgnoreCaseOrderByTitleAsc(String squadId);

    Optional<SquadLibraryItem> findByIdAndSquadIdIgnoreCase(String id, String squadId);

    long countBySquadIdIgnoreCase(String squadId);
}

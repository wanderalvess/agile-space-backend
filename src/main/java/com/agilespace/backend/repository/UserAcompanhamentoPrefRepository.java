package com.agilespace.backend.repository;

import com.agilespace.backend.domain.UserAcompanhamentoPref;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;

@Repository
public interface UserAcompanhamentoPrefRepository extends JpaRepository<UserAcompanhamentoPref, Long> {
    List<UserAcompanhamentoPref> findByUserId(String userId);

    List<UserAcompanhamentoPref> findBySquadIdAndUserIdIn(String squadId, Collection<String> userIds);
}

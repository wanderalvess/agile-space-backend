package com.agilespace.backend.repository;

import com.agilespace.backend.domain.PushPreference;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;

@Repository
public interface PushPreferenceRepository extends JpaRepository<PushPreference, PushPreference.Pk> {

    List<PushPreference> findByUserId(String userId);

    List<PushPreference> findByTipoAndUserIdIn(String tipo, Collection<String> userIds);
}

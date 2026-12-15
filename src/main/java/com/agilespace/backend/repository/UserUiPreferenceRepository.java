package com.agilespace.backend.repository;

import com.agilespace.backend.domain.UserUiPreference;
import org.springframework.data.jpa.repository.JpaRepository;

public interface UserUiPreferenceRepository extends JpaRepository<UserUiPreference, UserUiPreference.Key> {
}

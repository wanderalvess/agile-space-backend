package com.agilespace.backend.repository;

import com.agilespace.backend.domain.UserPermission;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface UserPermissionRepository extends JpaRepository<UserPermission, UserPermission.Key> {
    List<UserPermission> findByUserId(String userId);
    boolean existsByUserIdAndPermission(String userId, String permission);
}

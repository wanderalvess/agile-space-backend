package com.agilespace.backend.repository;

import com.agilespace.backend.domain.UserAcompanhamentoSetting;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;

@Repository
public interface UserAcompanhamentoSettingRepository extends JpaRepository<UserAcompanhamentoSetting, String> {
    List<UserAcompanhamentoSetting> findByUserIdIn(Collection<String> userIds);
}

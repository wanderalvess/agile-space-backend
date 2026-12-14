package com.agilespace.backend.repository;

import com.agilespace.backend.domain.AcompanhamentoDesignee;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface AcompanhamentoDesigneeRepository extends JpaRepository<AcompanhamentoDesignee, Long> {
    List<AcompanhamentoDesignee> findBySquadId(String squadId);

    List<AcompanhamentoDesignee> findByUserId(String userId);

    Optional<AcompanhamentoDesignee> findBySquadIdAndUserId(String squadId, String userId);
}

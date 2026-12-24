package com.agilespace.backend.repository;

import com.agilespace.backend.domain.PushSubscription;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

@Repository
public interface PushSubscriptionRepository extends JpaRepository<PushSubscription, String> {

    List<PushSubscription> findByUserIdOrderByCriadoEmDesc(String userId);

    Optional<PushSubscription> findByEndpoint(String endpoint);

    Optional<PushSubscription> findByIdAndUserId(String id, String userId);

    /** Aparelhos de contas ativas: conta desativada não recebe mais nada. */
    @Query("SELECT s FROM PushSubscription s WHERE s.userId IN :userIds "
            + "AND EXISTS (SELECT 1 FROM User u WHERE u.id = s.userId AND u.active = true)")
    List<PushSubscription> findDeContasAtivas(@Param("userIds") Collection<String> userIds);

    @Modifying
    @Transactional
    @Query("DELETE FROM PushSubscription s WHERE s.userId = :userId")
    int apagarDaPessoa(@Param("userId") String userId);

    /** Só apaga se ainda for o mesmo endereço: a pessoa pode ter religado o aparelho durante o envio. */
    @Modifying
    @Transactional
    @Query("DELETE FROM PushSubscription s WHERE s.id = :id AND s.endpoint = :endpoint")
    int apagarExpirado(@Param("id") String id, @Param("endpoint") String endpoint);

    @Modifying
    @Transactional
    @Query("UPDATE PushSubscription s SET s.ultimoEnvio = COALESCE(:envio, s.ultimoEnvio), s.ultimoErro = :erro WHERE s.id = :id")
    int registrar(@Param("id") String id, @Param("envio") LocalDateTime envio, @Param("erro") String erro);
}

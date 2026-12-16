package com.agilespace.backend.repository;

import com.agilespace.backend.domain.DiscrepanciaNotificacao;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;

@Repository
public interface DiscrepanciaNotificacaoRepository extends JpaRepository<DiscrepanciaNotificacao, String> {
    /** Notificações de uma squad desde um instante, para as chaves dadas (a mais recente por chave+tipo é escolhida no serviço). */
    List<DiscrepanciaNotificacao> findBySquadIdAndJiraKeyInAndCreatedAtAfter(String squadId, Collection<String> keys, LocalDateTime since);
}

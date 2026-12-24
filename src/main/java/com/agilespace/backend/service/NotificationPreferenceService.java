package com.agilespace.backend.service;

import com.agilespace.backend.domain.NotificationPreference;
import com.agilespace.backend.domain.PushPreference;
import com.agilespace.backend.repository.NotificationPreferenceRepository;
import com.agilespace.backend.repository.PushPreferenceRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Central de notificacoes de cada pessoa: lista os tipos de aviso e guarda o que ela desligou. */
@Service
@RequiredArgsConstructor
public class NotificationPreferenceService {

    static final String MSG_POR_SQUAD = "Este aviso é escolhido por squad, em Minhas squads.";

    private final NotificationPreferenceRepository repository;
    private final PushPreferenceRepository pushRepository;

    /** {@code noAparelho}: vai também ao celular ou computador em que a pessoa ligou os avisos. */
    public record Item(String tipo, String grupo, String titulo, String descricao, boolean essencial, boolean ativo, String gerenciadoEm,
                       boolean noAparelho) {}

    @Transactional(readOnly = true)
    public List<Item> listar(String userId) {
        Set<String> desligados = new HashSet<>();
        for (NotificationPreference p : repository.findByUserId(userId)) if (!p.isAtivo()) desligados.add(p.getTipo());
        Map<String, Boolean> aparelho = new HashMap<>();
        for (PushPreference p : pushRepository.findByUserId(userId)) aparelho.put(p.getTipo(), p.isAtivo());
        return NotificationCatalog.TIPOS.stream()
                .map(t -> new Item(t.chave(), t.grupo(), t.titulo(), t.descricao(), t.essencial(),
                        !t.opcional() || !desligados.contains(t.chave()), t.gerenciadoEm(),
                        aparelho.getOrDefault(t.chave(), padraoNoAparelho(t.chave()))))
                .toList();
    }

    @Transactional
    public List<Item> definir(String userId, String tipo, Boolean ativo) {
        NotificationCatalog.Tipo t = NotificationCatalog.porChave(tipo == null ? null : tipo.trim().toUpperCase())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Tipo de aviso desconhecido."));
        if (ativo == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Informe se o aviso fica ligado ou desligado.");
        if (t.essencial()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Este aviso é essencial e fica sempre ligado.");
        if (t.gerenciadoEm() != null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, MSG_POR_SQUAD);
        }
        if (ativo) {
            repository.deleteById(new NotificationPreference.Pk(userId, t.chave()));
        } else {
            repository.save(NotificationPreference.builder().userId(userId).tipo(t.chave()).ativo(false)
                    .atualizadoEm(ServerTime.now()).build());
        }
        return listar(userId);
    }

    private static boolean padraoNoAparelho(String tipo) {
        return NotificationCatalog.aparelho(tipo).map(NotificationCatalog.Aparelho::padrao).orElse(false);
    }

    /** Liga ou desliga um tipo só nos aparelhos; o sino não muda. Vale também para os essenciais. */
    @Transactional
    public List<Item> definirNoAparelho(String userId, String tipo, Boolean ativo) {
        NotificationCatalog.Tipo t = NotificationCatalog.porChave(tipo == null ? null : tipo.trim().toUpperCase())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Tipo de aviso desconhecido."));
        if (ativo == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Informe se o aviso vai ao aparelho.");
        pushRepository.save(PushPreference.builder().userId(userId).tipo(t.chave()).ativo(ativo).atualizadoEm(ServerTime.now()).build());
        return listar(userId);
    }

    /** Destinatarios que desligaram o tipo desta notificacao (vazio se o tipo nao e opcional ou nao e reconhecido). */
    @Transactional(readOnly = true)
    public Set<String> desligaramPara(String dedupeKey, java.util.Collection<String> userIds) {
        return NotificationCatalog.porDedupeKey(dedupeKey).filter(NotificationCatalog.Tipo::opcional)
                .map(t -> (Set<String>) new HashSet<>(repository.findUserIdsWithDisabled(t.chave(), userIds)))
                .orElse(Set.of());
    }
}

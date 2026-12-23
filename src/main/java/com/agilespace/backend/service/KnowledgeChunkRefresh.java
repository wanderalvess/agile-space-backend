package com.agilespace.backend.service;

import com.agilespace.backend.repository.KnowledgeRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.util.UUID;

/**
 * Ao subir, confere em segundo plano se os trechos de busca de cada artigo ainda batem com o texto e refaz só os que não
 * batem. Até a v4.58 editar um artigo não atualizava os trechos, então a busca achava o texto antigo. Um de cada vez, em
 * transações curtas; depois da primeira passada só compara.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class KnowledgeChunkRefresh {

    private final KnowledgeRepository knowledgeRepository;
    private final KnowledgeChunkService chunkService;

    @Value("${app.knowledge.refresh-chunks-on-start:true}")
    private boolean enabled;

    @EventListener(ApplicationReadyEvent.class)
    public void onReady() {
        if (!enabled) return;
        Thread t = new Thread(this::run, "knowledge-chunk-refresh");
        t.setDaemon(true);
        t.start();
    }

    int run() {
        int feitos = 0;
        try {
            for (UUID id : knowledgeRepository.findIdsWithChunks()) {
                try {
                    if (chunkService.refreshIfStale(id)) feitos++;
                } catch (RuntimeException e) {
                    log.warn("[conhecimento] trechos do artigo {} não foram refeitos: {}", id, e.getClass().getSimpleName());
                }
            }
            if (feitos > 0) log.info("[conhecimento] trechos de busca refeitos em {} artigo(s)", feitos);
        } catch (RuntimeException e) {
            log.warn("[conhecimento] conferência dos trechos não rodou: {}", e.getClass().getSimpleName());
        }
        return feitos;
    }
}

package com.agilespace.backend.service;

import com.agilespace.backend.domain.SquadLibraryItem;
import com.agilespace.backend.repository.SquadLibraryItemRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/** Biblioteca da squad: atalhos e snippets que a liderança mantém. A permissão é conferida no controller. */
@Service
@RequiredArgsConstructor
public class SquadLibraryService {

    static final int MAX_ITENS = 200;
    static final String ATALHO = "ATALHO", SNIPPET = "SNIPPET";

    private final SquadLibraryItemRepository repository;

    public record Request(String kind, String title, String description, String url, String content, String language) { }

    /** {@code podeEditar}: quem perguntou lidera a squad (ou é administrador). */
    public record Biblioteca(boolean podeEditar, List<SquadLibraryItem> itens) { }

    @Transactional(readOnly = true)
    public List<SquadLibraryItem> list(String squadId) {
        return repository.findBySquadIdIgnoreCaseOrderByTitleAsc(squadId);
    }

    @Transactional
    public SquadLibraryItem create(String squadId, Request req, String userId) {
        if (repository.countBySquadIdIgnoreCase(squadId) >= MAX_ITENS) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "A biblioteca da squad chegou ao limite de " + MAX_ITENS + " itens.");
        }
        LocalDateTime now = LocalDateTime.now();
        SquadLibraryItem item = SquadLibraryItem.builder().id(UUID.randomUUID().toString()).squadId(squadId)
                .createdBy(userId).createdAt(now).build();
        return repository.save(preencher(item, req, now));
    }

    @Transactional
    public SquadLibraryItem update(String squadId, String id, Request req) {
        return repository.save(preencher(achar(squadId, id), req, LocalDateTime.now()));
    }

    @Transactional
    public void delete(String squadId, String id) {
        repository.delete(achar(squadId, id));
    }

    private SquadLibraryItem achar(String squadId, String id) {
        return repository.findByIdAndSquadIdIgnoreCase(id, squadId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Item não encontrado na biblioteca desta squad."));
    }

    private static SquadLibraryItem preencher(SquadLibraryItem item, Request req, LocalDateTime now) {
        if (req == null) throw bad("Informe o item.");
        String kind = req.kind() == null ? "" : req.kind().trim().toUpperCase(Locale.ROOT);
        if (!ATALHO.equals(kind) && !SNIPPET.equals(kind)) throw bad("Escolha atalho ou snippet.");
        item.setKind(kind);
        item.setTitle(texto(req.title(), "O nome", WorkspaceService.MAX_TITLE, true));
        item.setDescription(texto(req.description(), "A descrição", 500, false));
        if (ATALHO.equals(kind)) {
            item.setUrl(WorkspaceService.requireHttpUrl(req.url()));
            item.setContent(null);
            item.setLanguage(null);
        } else {
            item.setUrl(null);
            item.setContent(texto(req.content(), "O texto do snippet", WorkspaceService.MAX_SNIPPET, true));
            item.setLanguage(texto(req.language(), "A linguagem", 64, false));
        }
        item.setUpdatedAt(now);
        return item;
    }

    private static String texto(String v, String rotulo, int max, boolean obrigatorio) {
        String t = v == null ? "" : v.trim();
        if (t.isEmpty()) {
            if (obrigatorio) throw bad(rotulo + " é obrigatório.");
            return null;
        }
        if (t.length() > max) throw bad(rotulo + " passa do limite de " + max + " caracteres.");
        return t;
    }

    private static ResponseStatusException bad(String msg) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, msg);
    }
}

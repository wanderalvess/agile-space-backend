package com.agilespace.backend.controller;

import com.agilespace.backend.domain.SquadLibraryItem;
import com.agilespace.backend.security.JwtAuthenticationFilter;
import com.agilespace.backend.service.SquadAccessService;
import com.agilespace.backend.service.SquadLibraryService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** Biblioteca da squad. Leitura: quem é da squad; escrita: só a liderança dela ou um administrador. */
@RestController
@RequestMapping("/api/squads/{squadId}/biblioteca")
@RequiredArgsConstructor
public class SquadLibraryController {

    private final SquadLibraryService service;
    private final SquadAccessService squadAccessService;

    @GetMapping
    public SquadLibraryService.Biblioteca list(@PathVariable String squadId, HttpServletRequest request) {
        squadAccessService.requireSquadReadAccess(squadId, request);
        return new SquadLibraryService.Biblioteca(lidera(squadId, request), service.list(squadId));
    }

    @PostMapping
    public ResponseEntity<SquadLibraryItem> create(@PathVariable String squadId,
            @RequestBody(required = false) SquadLibraryService.Request body, HttpServletRequest request) {
        requireLeadership(squadId, request);
        return ResponseEntity.status(HttpStatus.CREATED).body(service.create(squadId, body, userId(request)));
    }

    @PutMapping("/{id}")
    public SquadLibraryItem update(@PathVariable String squadId, @PathVariable String id,
            @RequestBody(required = false) SquadLibraryService.Request body, HttpServletRequest request) {
        requireLeadership(squadId, request);
        return service.update(squadId, id, body);
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable String squadId, @PathVariable String id, HttpServletRequest request) {
        requireLeadership(squadId, request);
        service.delete(squadId, id);
        return ResponseEntity.noContent().build();
    }

    private void requireLeadership(String squadId, HttpServletRequest request) {
        if (!lidera(squadId, request)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "Só a liderança da squad ou um administrador pode alterar a biblioteca da squad.");
        }
    }

    private boolean lidera(String squadId, HttpServletRequest request) {
        return squadAccessService.isSquadLeadership(squadId, userId(request),
                (String) request.getAttribute(JwtAuthenticationFilter.ATTR_USER_ROLE));
    }

    private static String userId(HttpServletRequest request) {
        return (String) request.getAttribute(JwtAuthenticationFilter.ATTR_USER_ID);
    }
}

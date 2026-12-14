package com.agilespace.backend.controller;

import com.agilespace.backend.domain.Squad;
import com.agilespace.backend.domain.User;
import com.agilespace.backend.repository.SquadRepository;
import com.agilespace.backend.service.AcompanhamentoAccess;
import com.agilespace.backend.service.AcompanhamentoDesigneeService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Designados do Acompanhamento. Só a liderança da squad libera ou tira o acesso de outra pessoa (403 caso contrário); o
 * designado só vê as horas. {@code /acesso} diz a qualquer pessoa logada em que squads ela vê o painel por designação.
 * Ver docs/acompanhamento-api.md.
 */
@RestController
@RequestMapping("/api/me/acompanhamento")
@RequiredArgsConstructor
public class AcompanhamentoDesignadosController {

    private final AcompanhamentoAccess access;
    private final AcompanhamentoDesigneeService service;
    private final SquadRepository squadRepository;

    public record AddRequest(String userId, String email) { }

    public record AcessoResponse(List<AcompanhamentoDesigneeService.Access> designated) { }

    /** Uma entrada por squad que a pessoa lidera e que tem projeto do Jira. */
    @GetMapping("/designados")
    public ResponseEntity<List<AcompanhamentoDesigneeService.SquadDesignees>> list(HttpServletRequest request) {
        User user = access.currentUser(request);
        Set<String> led = access.leadSquadIds(user);
        List<Squad> squads = new ArrayList<>();
        for (Squad s : squadRepository.findAllById(led)) {
            if (s.getJiraProjectKey() != null && !s.getJiraProjectKey().isBlank()) squads.add(s);
        }
        squads.sort(Comparator.comparing(s -> s.getJiraProjectKey().toLowerCase(Locale.ROOT)));
        return noStore(squads.stream().map(service::view).toList());
    }

    @PostMapping("/designados/{squadId}")
    public ResponseEntity<AcompanhamentoDesigneeService.SquadDesignees> add(@PathVariable String squadId, @RequestBody AddRequest body,
                                                                            HttpServletRequest request) {
        User user = access.currentUser(request);
        Squad squad = requireLed(user, squadId);
        return noStore(service.add(squad, body == null ? null : body.userId(), body == null ? null : body.email(), user));
    }

    @DeleteMapping("/designados/{squadId}/{userId}")
    public ResponseEntity<AcompanhamentoDesigneeService.SquadDesignees> remove(@PathVariable String squadId, @PathVariable String userId,
                                                                               HttpServletRequest request) {
        User user = access.currentUser(request);
        Squad squad = requireLed(user, squadId);
        return noStore(service.remove(squad, userId));
    }

    @GetMapping("/acesso")
    public ResponseEntity<AcessoResponse> acesso(HttpServletRequest request) {
        User user = access.currentUser(request);
        return noStore(new AcessoResponse(service.accessOf(user.getId())));
    }

    private Squad requireLed(User user, String squadId) {
        if (!access.leadSquadIds(user).contains(squadId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Só a liderança da squad libera o Acompanhamento para outras pessoas.");
        }
        Squad squad = squadRepository.findById(squadId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Squad não encontrada."));
        if (squad.getJiraProjectKey() == null || squad.getJiraProjectKey().isBlank()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Esta squad ainda não tem projeto do Jira configurado.");
        }
        return squad;
    }

    private static <T> ResponseEntity<T> noStore(T body) {
        return ResponseEntity.ok().header(HttpHeaders.CACHE_CONTROL, "no-store").body(body);
    }
}

package com.agilespace.backend.controller;

import com.agilespace.backend.domain.Squad;
import com.agilespace.backend.domain.User;
import com.agilespace.backend.dto.MembershipDto;
import com.agilespace.backend.repository.SquadRepository;
import com.agilespace.backend.repository.UserRepository;
import com.agilespace.backend.security.JwtAuthenticationFilter;
import com.agilespace.backend.service.GoogleChatClient;
import com.agilespace.backend.service.MembershipService;
import com.agilespace.backend.service.SquadChatService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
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

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Webhook do Google Chat das squads que a pessoa lidera (painel Acompanhamento). Só a liderança da squad lê ou muda; a
 * URL do webhook (key e token) nunca volta pela API, só "configurado" e o final do id do espaço. Ver docs/acompanhamento-api.md.
 */
@RestController
@RequestMapping("/api/me/acompanhamento/chat")
@RequiredArgsConstructor
public class AcompanhamentoChatController {

    /** Intervalo mínimo entre dois testes da mesma squad: o botão não vira disparador de mensagens. */
    static final long TEST_COOLDOWN_MILLIS = 10_000L;

    private final UserRepository userRepository;
    private final MembershipService membershipService;
    private final SquadChatService chatService;
    private final SquadRepository squadRepository;

    private final Map<String, Long> lastTestBySquad = new ConcurrentHashMap<>();

    public record WebhookRequest(String url) { }

    @GetMapping
    public ResponseEntity<List<SquadChatService.Status>> list(HttpServletRequest request) {
        Set<String> led = ledSquads(request);
        List<SquadChatService.Status> out = led.stream().map(chatService::status).toList();
        return ResponseEntity.ok().header(HttpHeaders.CACHE_CONTROL, "no-store").body(out);
    }

    @PutMapping("/{squadId}")
    public ResponseEntity<SquadChatService.Status> save(@PathVariable String squadId, @RequestBody WebhookRequest body,
                                                        HttpServletRequest request) {
        String userId = requireLed(squadId, request);
        try {
            SquadChatService.Status s = chatService.save(squadId, body == null ? null : body.url(), userId);
            return ResponseEntity.ok().header(HttpHeaders.CACHE_CONTROL, "no-store").body(s);
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
        }
    }

    @DeleteMapping("/{squadId}")
    public ResponseEntity<Void> remove(@PathVariable String squadId, HttpServletRequest request) {
        requireLed(squadId, request);
        chatService.remove(squadId);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/{squadId}/teste")
    public ResponseEntity<SquadChatService.Status> test(@PathVariable String squadId, HttpServletRequest request) {
        requireLed(squadId, request);
        long now = System.currentTimeMillis();
        Long last = lastTestBySquad.get(squadId);
        if (last != null && now - last < TEST_COOLDOWN_MILLIS) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Espere alguns segundos antes de enviar outro teste.");
        }
        lastTestBySquad.put(squadId, now);
        String name = squadRepository.findById(squadId).map(Squad::getName).orElse(squadId);
        GoogleChatClient.Result r = chatService.sendTest(squadId, name)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Esta squad não tem webhook do Google Chat."));
        if (!r.ok()) {
            // 424 (e não 502): o ErrorMessageAdvice só leva o texto das 4xx ao navegador, e a pessoa precisa ler o motivo.
            throw new ResponseStatusException(HttpStatus.FAILED_DEPENDENCY, r.error());
        }
        return ResponseEntity.ok().header(HttpHeaders.CACHE_CONTROL, "no-store").body(chatService.status(squadId));
    }

    private String requireLed(String squadId, HttpServletRequest request) {
        User user = currentUser(request);
        if (!ledSquads(user).contains(squadId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Só a liderança da squad configura o Google Chat.");
        }
        return user.getId();
    }

    private Set<String> ledSquads(HttpServletRequest request) {
        return ledSquads(currentUser(request));
    }

    private Set<String> ledSquads(User user) {
        List<MembershipDto> memberships = membershipService.membershipsOf(user);
        Set<String> led = new LinkedHashSet<>();
        for (MembershipDto m : memberships) {
            if (m.leadership() && m.projectId() != null && !m.projectId().isBlank()) led.add(m.projectId());
        }
        return led;
    }

    private User currentUser(HttpServletRequest request) {
        Object attr = request.getAttribute(JwtAuthenticationFilter.ATTR_USER_ID);
        if (!(attr instanceof String userId) || userId.isBlank()) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Sessão inválida ou expirada");
        }
        return userRepository.findById(userId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Sessão inválida ou expirada"));
    }
}

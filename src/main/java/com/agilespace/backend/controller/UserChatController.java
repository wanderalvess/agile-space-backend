package com.agilespace.backend.controller;

import com.agilespace.backend.security.JwtAuthenticationFilter;
import com.agilespace.backend.service.GoogleChatClient;
import com.agilespace.backend.service.UserChatService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * "Meu Google Chat": cada pessoa configura o proprio webhook. Quem chama so le e muda o dele; a URL (key e token)
 * nunca volta pela API, so "configurado" e o final do id do espaco.
 */
@RestController
@RequestMapping("/api/me/notificacoes/chat")
@RequiredArgsConstructor
public class UserChatController {

    /** Intervalo minimo entre dois testes da mesma pessoa: o botao nao vira disparador de mensagens. */
    static final long TEST_COOLDOWN_MILLIS = 10_000L;

    private final UserChatService chatService;
    private final Map<String, Long> lastTestByUser = new ConcurrentHashMap<>();

    public record WebhookRequest(String url) { }

    @GetMapping
    public ResponseEntity<UserChatService.Status> status(HttpServletRequest request) {
        return noStore(chatService.status(userId(request)));
    }

    @PutMapping
    public ResponseEntity<UserChatService.Status> save(@RequestBody WebhookRequest body, HttpServletRequest request) {
        String userId = userId(request);
        try {
            return noStore(chatService.save(userId, body == null ? null : body.url()));
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
        }
    }

    @DeleteMapping
    public ResponseEntity<Void> remove(HttpServletRequest request) {
        chatService.remove(userId(request));
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/teste")
    public ResponseEntity<UserChatService.Status> test(HttpServletRequest request) {
        String userId = userId(request);
        long now = System.currentTimeMillis();
        Long last = lastTestByUser.get(userId);
        if (last != null && now - last < TEST_COOLDOWN_MILLIS) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Espere alguns segundos antes de enviar outro teste.");
        }
        lastTestByUser.put(userId, now);
        GoogleChatClient.Result r = chatService.sendTest(userId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Você ainda não configurou o seu Google Chat."));
        if (!r.ok()) {
            // 424 (e nao 502): o ErrorMessageAdvice so leva o texto das 4xx ao navegador, e a pessoa precisa ler o motivo.
            throw new ResponseStatusException(HttpStatus.FAILED_DEPENDENCY, r.error());
        }
        return noStore(chatService.status(userId));
    }

    private static ResponseEntity<UserChatService.Status> noStore(UserChatService.Status s) {
        return ResponseEntity.ok().header(HttpHeaders.CACHE_CONTROL, "no-store").body(s);
    }

    private static String userId(HttpServletRequest request) {
        Object attr = request.getAttribute(JwtAuthenticationFilter.ATTR_USER_ID);
        if (!(attr instanceof String id) || id.isBlank()) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Sessão inválida ou expirada");
        }
        return id;
    }
}

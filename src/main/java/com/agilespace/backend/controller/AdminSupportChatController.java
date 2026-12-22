package com.agilespace.backend.controller;

import com.agilespace.backend.security.JwtAuthenticationFilter;
import com.agilespace.backend.service.GoogleChatClient;
import com.agilespace.backend.service.SupportChatService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.concurrent.atomic.AtomicLong;

/**
 * Google Chat da equipe de suporte. O JwtAuthenticationFilter já exige role=ADMIN em /api/admin/**; o controller confere
 * de novo. A URL (key e token) nunca volta pela API.
 */
@RestController
@RequestMapping("/api/admin/chamados/chat")
@RequiredArgsConstructor
public class AdminSupportChatController {

    static final long TEST_COOLDOWN_MILLIS = 10_000L;

    private final SupportChatService chatService;
    private final AtomicLong lastTest = new AtomicLong();

    public record WebhookRequest(String url) { }

    @GetMapping
    public ResponseEntity<SupportChatService.Status> status(HttpServletRequest request) {
        requireAdmin(request);
        return noStore(chatService.status());
    }

    @PutMapping
    public ResponseEntity<SupportChatService.Status> save(@RequestBody WebhookRequest body, HttpServletRequest request) {
        requireAdmin(request);
        try {
            return noStore(chatService.save(body == null ? null : body.url(),
                    (String) request.getAttribute(JwtAuthenticationFilter.ATTR_USER_ID)));
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
        }
    }

    @DeleteMapping
    public ResponseEntity<Void> remove(HttpServletRequest request) {
        requireAdmin(request);
        chatService.remove();
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/teste")
    public ResponseEntity<SupportChatService.Status> test(HttpServletRequest request) {
        requireAdmin(request);
        long now = System.currentTimeMillis();
        long last = lastTest.get();
        if (now - last < TEST_COOLDOWN_MILLIS || !lastTest.compareAndSet(last, now)) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Espere alguns segundos antes de enviar outro teste.");
        }
        GoogleChatClient.Result r = chatService.sendTest()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "O Google Chat do Suporte ainda não foi configurado."));
        if (!r.ok()) {
            // 424 (e não 502): o ErrorMessageAdvice só leva o texto das 4xx ao navegador.
            throw new ResponseStatusException(HttpStatus.FAILED_DEPENDENCY, r.error());
        }
        return noStore(chatService.status());
    }

    private static ResponseEntity<SupportChatService.Status> noStore(SupportChatService.Status s) {
        return ResponseEntity.ok().header(HttpHeaders.CACHE_CONTROL, "no-store").body(s);
    }

    private static void requireAdmin(HttpServletRequest request) {
        if (!"ADMIN".equals(request.getAttribute(JwtAuthenticationFilter.ATTR_USER_ROLE))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Acesso restrito a administradores.");
        }
    }
}

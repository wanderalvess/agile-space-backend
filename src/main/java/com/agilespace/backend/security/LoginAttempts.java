package com.agilespace.backend.security;

import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * Freio de tentativas de senha por conta, em memória (instância única, como o {@link RateLimitFilter}). O limite por IP
 * não segura quem troca de IP para adivinhar a senha da mesma pessoa. Depois de {@value #MAX_FAILURES} erros em
 * 15 minutos a conta espera a janela acabar; acertar a senha ou redefini-la zera a contagem.
 */
@Component
public class LoginAttempts {

    static final int MAX_FAILURES = 10;
    static final Duration WINDOW = Duration.ofMinutes(15);
    static final int MAX_KEYS = 20_000;

    private record Janela(Instant inicio, int erros) {}

    private final ConcurrentMap<String, Janela> porConta = new ConcurrentHashMap<>();
    private final Clock clock;

    public LoginAttempts() {
        this(Clock.systemUTC());
    }

    LoginAttempts(Clock clock) {
        this.clock = clock;
    }

    /** Minutos que faltam para poder tentar de novo; 0 se pode tentar agora. */
    public long minutesBlocked(String conta) {
        Janela j = porConta.get(conta);
        if (j == null || j.erros() < MAX_FAILURES) return 0;
        long s = Duration.between(clock.instant(), j.inicio().plus(WINDOW)).getSeconds();
        return s <= 0 ? 0 : s / 60 + 1;
    }

    public void failed(String conta) {
        Instant now = clock.instant();
        if (porConta.size() >= MAX_KEYS && !porConta.containsKey(conta)) {
            porConta.values().removeIf(j -> !now.isBefore(j.inicio().plus(WINDOW)));
            if (porConta.size() >= MAX_KEYS) porConta.clear();
        }
        porConta.merge(conta, new Janela(now, 1), (old, novo) ->
                now.isBefore(old.inicio().plus(WINDOW)) ? new Janela(old.inicio(), old.erros() + 1) : novo);
    }

    public void clear(String conta) {
        porConta.remove(conta);
    }
}

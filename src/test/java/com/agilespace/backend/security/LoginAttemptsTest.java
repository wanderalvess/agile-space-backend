package com.agilespace.backend.security;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

import static org.junit.jupiter.api.Assertions.*;

class LoginAttemptsTest {

    private static class Relogio extends Clock {
        Instant agora = Instant.parse("2026-12-23T12:00:00Z");
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId z) { return this; }
        @Override public Instant instant() { return agora; }
    }

    @Test
    @DisplayName("Trava só depois de 10 erros, só aquela conta, e libera em 15 minutos")
    void trava() {
        Relogio r = new Relogio();
        LoginAttempts t = new LoginAttempts(r);
        for (int i = 0; i < 9; i++) t.failed("ana");
        assertEquals(0, t.minutesBlocked("ana"));
        t.failed("ana");
        assertTrue(t.minutesBlocked("ana") > 0);
        assertEquals(0, t.minutesBlocked("bia"));
        r.agora = r.agora.plus(Duration.ofMinutes(15));
        assertEquals(0, t.minutesBlocked("ana"));
        t.failed("ana");
        assertEquals(0, t.minutesBlocked("ana"));
    }

    @Test
    @DisplayName("Acertar a senha zera a contagem")
    void zera() {
        LoginAttempts t = new LoginAttempts();
        for (int i = 0; i < 9; i++) t.failed("ana");
        t.clear("ana");
        t.failed("ana");
        assertEquals(0, t.minutesBlocked("ana"));
    }
}

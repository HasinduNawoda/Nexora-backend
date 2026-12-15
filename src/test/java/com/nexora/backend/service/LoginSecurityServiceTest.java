package com.nexora.backend.service;

import com.nexora.backend.exception.RateLimitExceededException;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

class LoginSecurityServiceTest {

    private static class MutableClock extends Clock {
        private final AtomicLong millis = new AtomicLong(1_700_000_000_000L);

        @Override
        public ZoneOffset getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return Instant.ofEpochMilli(millis.get());
        }

        void advanceMillis(long delta) {
            millis.addAndGet(delta);
        }
    }

    @Test
    void honeypotTriggerQuarantinesIpUntilTtlExpires() {
        MutableClock clock = new MutableClock();
        LoginSecurityService service = new LoginSecurityService(clock);

        service.recordHoneypotTrigger("198.51.100.10", "FORM_FIELD_TRAP", "/api/auth/login", "BotUA/1.0\r\nInjected", "admin");
        assertTrue(service.isQuarantined("198.51.100.10"));
        assertThrows(RateLimitExceededException.class, () -> service.checkLoginAllowed("198.51.100.10", "admin"));

        LoginSecurityService.SecuritySummary summary = service.getSecuritySummary();
        assertEquals(1, summary.activeQuarantinedIps());
        assertEquals(1, summary.totalEventsRecorded());
        assertFalse(summary.recentEvents().get(0).userAgent().contains("\n"));

        clock.advanceMillis(LoginSecurityService.HONEYPOT_BAN_DURATION_MS + 1000L);
        assertFalse(service.isQuarantined("198.51.100.10"));
        assertDoesNotThrow(() -> service.checkLoginAllowed("198.51.100.10", "admin"));
    }

    @Test
    void failedLoginsLockOutAfterFiveAttemptsAndSuccessResetsCounter() {
        MutableClock clock = new MutableClock();
        LoginSecurityService service = new LoginSecurityService(clock);

        for (int i = 0; i < 4; i++) {
            service.checkLoginAllowed("203.0.113.5", "admin");
            service.recordFailedAttempt("203.0.113.5", "admin");
        }
        assertDoesNotThrow(() -> service.checkLoginAllowed("203.0.113.5", "admin"));

        service.recordFailedAttempt("203.0.113.5", "admin");
        assertThrows(RateLimitExceededException.class, () -> service.checkLoginAllowed("203.0.113.5", "admin"));

        clock.advanceMillis(LoginSecurityService.LOCKOUT_DURATION_MS + 1000L);
        assertDoesNotThrow(() -> service.checkLoginAllowed("203.0.113.5", "admin"));

        service.recordFailedAttempt("203.0.113.5", "admin");
        service.recordSuccessfulLogin("203.0.113.5", "admin");
        for (int i = 0; i < 4; i++) {
            service.recordFailedAttempt("203.0.113.5", "admin");
        }
        assertDoesNotThrow(() -> service.checkLoginAllowed("203.0.113.5", "admin"));
    }

    @Test
    void eventRingBufferRemainsStrictlyBounded() {
        MutableClock clock = new MutableClock();
        LoginSecurityService service = new LoginSecurityService(clock);

        for (int i = 0; i < 300; i++) {
            service.recordHoneypotTrigger("10.0.0." + (i % 250), "DECOY_ENDPOINT", "/.env", "Scanner", null);
        }
        assertEquals(LoginSecurityService.MAX_SECURITY_EVENTS, service.getSecuritySummary().recentEvents().size());
    }
}

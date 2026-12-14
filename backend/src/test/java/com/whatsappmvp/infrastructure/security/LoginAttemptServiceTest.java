package com.whatsappmvp.infrastructure.security;

import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;

class LoginAttemptServiceTest {

    /** Reloj que se puede adelantar a mano. */
    static class MutableClock extends Clock {
        Instant now = Instant.parse("2026-12-15T10:00:00Z");
        @Override public java.time.ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(java.time.ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
    }

    private final MutableClock clock = new MutableClock();
    private final LoginAttemptService service = new LoginAttemptService(clock);

    @Test
    void bloqueaElCorreoTras5FallosYSeLiberaALos15Minutos() {
        for (int i = 0; i < 4; i++) service.recordFailure("Admin@Bendito.com", "1.1.1.1");
        assertThat(service.isBlocked("admin@bendito.com", "2.2.2.2")).isFalse();
        service.recordFailure("admin@bendito.com", "1.1.1.1");
        assertThat(service.isBlocked("admin@bendito.com", "2.2.2.2")).isTrue();

        clock.now = clock.now.plus(Duration.ofMinutes(16));
        assertThat(service.isBlocked("admin@bendito.com", "2.2.2.2")).isFalse();
    }

    @Test
    void bloqueaLaIpQueProbóMuchosCorreos() {
        for (int i = 0; i < LoginAttemptService.MAX_PER_IP; i++) service.recordFailure("u" + i + "@x.com", "9.9.9.9");
        assertThat(service.isBlocked("otro@x.com", "9.9.9.9")).isTrue();
        assertThat(service.isBlocked("otro@x.com", "8.8.8.8")).isFalse();
    }

    @Test
    void unLoginCorrectoLimpiaElContadorDelCorreo() {
        for (int i = 0; i < 4; i++) service.recordFailure("admin@bendito.com", "1.1.1.1");
        service.recordSuccess("admin@bendito.com");
        service.recordFailure("admin@bendito.com", "1.1.1.1");
        assertThat(service.isBlocked("admin@bendito.com", "1.1.1.1")).isFalse();
    }
}

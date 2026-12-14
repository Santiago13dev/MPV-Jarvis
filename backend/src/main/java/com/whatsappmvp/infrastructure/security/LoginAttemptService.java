package com.whatsappmvp.infrastructure.security;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Freno a la adivinanza de contraseñas en /api/auth/login: después de 5 intentos fallidos en 15
 * minutos para el mismo correo, o 20 desde la misma IP, el login responde 429 hasta que pase la
 * ventana. Un login correcto limpia el contador de ese correo.
 */
@Component
public class LoginAttemptService {

    static final int MAX_PER_EMAIL = 5;
    static final int MAX_PER_IP = 20;
    static final Duration WINDOW = Duration.ofMinutes(15);

    private record Attempts(int count, Instant windowStart) {}

    private final ConcurrentHashMap<String, Attempts> attempts = new ConcurrentHashMap<>();
    private final Clock clock;

    public LoginAttemptService() {
        this(Clock.systemUTC());
    }

    LoginAttemptService(Clock clock) {
        this.clock = clock;
    }

    public boolean isBlocked(String email, String ip) {
        return count(emailKey(email)) >= MAX_PER_EMAIL || count(ipKey(ip)) >= MAX_PER_IP;
    }

    public void recordFailure(String email, String ip) {
        increment(emailKey(email));
        increment(ipKey(ip));
    }

    public void recordSuccess(String email) {
        attempts.remove(emailKey(email));
    }

    private int count(String key) {
        Attempts current = attempts.get(key);
        if (current == null || expired(current)) return 0;
        return current.count();
    }

    private void increment(String key) {
        attempts.compute(key, (k, current) -> current == null || expired(current)
                ? new Attempts(1, clock.instant())
                : new Attempts(current.count() + 1, current.windowStart()));
    }

    private boolean expired(Attempts value) {
        return value.windowStart().plus(WINDOW).isBefore(clock.instant());
    }

    private static String emailKey(String email) {
        return "email:" + (email == null ? "" : email.trim().toLowerCase(Locale.ROOT));
    }

    private static String ipKey(String ip) {
        return "ip:" + (ip == null ? "" : ip);
    }

    @Scheduled(fixedDelay = 600_000)
    void cleanUp() {
        attempts.entrySet().removeIf(entry -> expired(entry.getValue()));
    }
}

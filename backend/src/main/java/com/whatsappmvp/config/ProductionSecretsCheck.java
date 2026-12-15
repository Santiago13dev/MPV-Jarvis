package com.whatsappmvp.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.annotation.Profile;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * En producción (perfil "prod") el backend se niega a quedar en servicio con las claves de prueba que
 * trae application.yml (devsecret, admin123…) o con los textos de ejemplo de .env.example: si falta
 * una variable en el .env del servidor, antes arrancaba en silencio con esos valores.
 *
 * Claves solo "débiles" (cortas) no detienen el arranque: se registran como ERROR en el log para
 * cambiarlas sin tumbar el bot.
 */
@Slf4j
@Component
@Profile("prod")
@RequiredArgsConstructor
public class ProductionSecretsCheck {

    /** Valores por defecto de application.yml y textos de ejemplo de .env.example / la guía. */
    static final Set<String> KNOWN_INSECURE = Set.of(
            "devsecret",
            "devsecretlongstringforjwtatleast64charslongfortesting123456789",
            "admin123",
            "admin@example.com",
            "ACA_UN_SECRET_MINIMO_64_CHARS_PARA_JWT_SEGURO",
            "CAMBIA_ESTO_por_una_cadena_aleatoria_de_al_menos_64_caracteres",
            "miNegocioWhatsappMVP2026SecretoSuperLargoYAleatorioParaJWT123456789",
            "tu_password_seguro",
            "CAMBIA_ESTO_por_una_contraseña_segura",
            "ACA_TU_SECRET_WEBHOOK",
            "ACA_TU_PASSWORD_SEGURO",
            "tu@email.com");

    private final AppProperties props;

    @EventListener(ApplicationReadyEvent.class)
    public void verify() {
        List<String> fatal = new ArrayList<>();
        List<String> weak = new ArrayList<>();

        check("JWT_SECRET", props.getJwt().getSecret(), 64, fatal, weak);
        check("WA_WEBHOOK_SECRET", props.getWhatsapp().getWebhookSecret(), 24, fatal, weak);
        check("ADMIN_PASSWORD", props.getAdmin().getPassword(), 12, fatal, weak);
        if (KNOWN_INSECURE.contains(props.getAdmin().getEmail())) {
            fatal.add("ADMIN_EMAIL usa el valor de prueba");
        }

        weak.forEach(problem -> log.error("[Seguridad] {} — cámbialo en el .env del servidor", problem));
        if (!fatal.isEmpty()) {
            fatal.forEach(problem -> log.error("[Seguridad] {}", problem));
            throw new IllegalStateException("Configuración insegura en producción: " + String.join("; ", fatal));
        }
    }

    static void check(String name, String value, int minLength, List<String> fatal, List<String> weak) {
        if (value == null || value.isBlank()) {
            fatal.add(name + " está vacío");
        } else if (KNOWN_INSECURE.contains(value.trim())) {
            fatal.add(name + " usa el valor de prueba o el de ejemplo");
        } else if (value.length() < minLength) {
            weak.add(name + " es muy corto (mínimo " + minLength + " caracteres)");
        }
    }
}

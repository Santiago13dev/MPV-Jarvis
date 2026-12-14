package com.whatsappmvp.config;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ProductionSecretsCheckTest {

    private AppProperties props(String jwt, String webhook, String email, String password) {
        AppProperties props = new AppProperties();
        props.getJwt().setSecret(jwt);
        props.getWhatsapp().setWebhookSecret(webhook);
        props.getAdmin().setEmail(email);
        props.getAdmin().setPassword(password);
        return props;
    }

    private static final String STRONG_JWT = "x".repeat(70);

    @Test
    void conClavesFuertesArranca() {
        new ProductionSecretsCheck(props(STRONG_JWT, "w".repeat(30), "dueno@bendito.com", "una-clave-larga-123")).verify();
    }

    @Test
    void conLosValoresDePruebaNoArranca() {
        assertThatThrownBy(() -> new ProductionSecretsCheck(
                props("devsecretlongstringforjwtatleast64charslongfortesting123456789", "devsecret",
                        "admin@example.com", "admin123")).verify())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("JWT_SECRET")
                .hasMessageContaining("WA_WEBHOOK_SECRET")
                .hasMessageContaining("ADMIN_PASSWORD")
                .hasMessageContaining("ADMIN_EMAIL");
    }

    @Test
    void unaClaveCortaSoloAvisaSinTumbarElBot() {
        List<String> fatal = new ArrayList<>();
        List<String> weak = new ArrayList<>();
        ProductionSecretsCheck.check("ADMIN_PASSWORD", "corta", 12, fatal, weak);
        assertThat(fatal).isEmpty();
        assertThat(weak).hasSize(1);
        ProductionSecretsCheck.check("JWT_SECRET", "", 64, fatal, weak);
        assertThat(fatal).containsExactly("JWT_SECRET está vacío");
    }
}

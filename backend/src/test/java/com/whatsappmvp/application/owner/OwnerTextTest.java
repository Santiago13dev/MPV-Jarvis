package com.whatsappmvp.application.owner;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class OwnerTextTest {

    @Test
    void sameNumberToleratesCountryCodeAndFormatting() {
        assertThat(OwnerText.sameNumber("573142617362", "3142617362")).isTrue();
        assertThat(OwnerText.sameNumber("+57 314 261 7362", "573142617362")).isTrue();
        assertThat(OwnerText.sameNumber("573142617362", "573142617363")).isFalse();
        assertThat(OwnerText.sameNumber("573142617362", null)).isFalse();
        assertThat(OwnerText.sameNumber("12345", "12345")).isFalse();   // muy corto para ser un celular
    }

    @Test
    void readsChatNumbersFromCommandsAndQuotedNotices() {
        assertThat(OwnerText.numbered("#12 hola, ya te ayudo")).hasValueSatisfying(n -> {
            assertThat(n.number()).isEqualTo(12);
            assertThat(n.text()).isEqualTo("hola, ya te ayudo");
        });
        assertThat(OwnerText.numbered("#7")).hasValueSatisfying(n -> assertThat(n.text()).isNull());
        assertThat(OwnerText.numbered("#fin")).isEmpty();
        assertThat(OwnerText.chatRef("🙋 *Cliente necesita atención* — Chat #34\n...")).contains(34);
        assertThat(OwnerText.chatRef("sin número")).isEmpty();
        // Un resumen con número de reserva (#104) no debe elegir un chat
        assertThat(OwnerText.chatRef("• 12:00 PM · Juan · 5 pers. (#104)")).isEmpty();
    }

    @Test
    void commandWordIgnoresAccentsAndCase() {
        assertThat(OwnerText.commandWord("#Mañana")).isEqualTo("manana");
        assertThat(OwnerText.commandWord("#fin 12")).isEqualTo("fin");
        assertThat(OwnerText.commandArg("#fin 12")).isEqualTo("12");
        assertThat(OwnerText.commandWord("hola")).isEmpty();
    }

    @Test
    void phonesAreShownTheWayColombiansWriteThem() {
        assertThat(OwnerText.prettyPhone("573001112233")).isEqualTo("300 111 2233");
        assertThat(OwnerText.toJid("3001112233")).isEqualTo("573001112233@s.whatsapp.net");
        assertThat(OwnerText.prettyPhone("48301856550957123")).isEqualTo("número oculto");
    }
}

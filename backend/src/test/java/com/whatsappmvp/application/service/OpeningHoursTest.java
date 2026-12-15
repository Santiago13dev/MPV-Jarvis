package com.whatsappmvp.application.service;

import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;

/** "¿Están abiertos hoy?" se contesta con la fecha y la hora reales. */
class OpeningHoursTest {

    // 2026-12-19 es sábado; 2026-12-16 es miércoles; 2027-01-11 es lunes festivo (Reyes)
    @Test
    void onASaturdayBeforeFiveItSaysWeAreOpen() {
        assertThat(OpeningHours.answer("hola, ¿están abiertos hoy?", LocalDateTime.of(2026, 12, 19, 13, 0)))
                .hasValueSatisfying(a -> assertThat(a).startsWith("¡Sí! Estamos abiertos").contains("5:00 PM"));
    }

    @Test
    void earlyOnAnOpenDayItSaysWhenWeOpen() {
        assertThat(OpeningHours.answer("abren hoy?", LocalDateTime.of(2026, 12, 19, 9, 0)))
                .hasValueSatisfying(a -> assertThat(a).contains("11:30 AM"));
    }

    @Test
    void afterFiveItWarnsTheFoodMayBeOver() {
        assertThat(OpeningHours.answer("estan abiertos?", LocalDateTime.of(2026, 12, 19, 18, 0)))
                .hasValueSatisfying(a -> assertThat(a).contains("ya no quede comida").contains("domingo 20 de diciembre"));
    }

    @Test
    void onAClosedDayItGivesTheNextOpenDay() {
        assertThat(OpeningHours.answer("¿abren hoy?", LocalDateTime.of(2026, 12, 16, 12, 0)))
                .hasValueSatisfying(a -> assertThat(a).startsWith("Hoy miércoles no abrimos").contains("sábado 19 de diciembre"));
    }

    @Test
    void tomorrowAndHolidayMondaysAreUnderstood() {
        assertThat(OpeningHours.answer("abren mañana?", LocalDateTime.of(2027, 1, 10, 12, 0)))
                .hasValueSatisfying(a -> assertThat(a).startsWith("¡Sí! Mañana lunes abrimos"));
        assertThat(OpeningHours.answer("abren mañana?", LocalDateTime.of(2026, 12, 15, 12, 0)))
                .hasValueSatisfying(a -> assertThat(a).startsWith("Mañana miércoles no abrimos"));
    }

    @Test
    void otherMessagesAreNotTouched() {
        assertThat(OpeningHours.answer("quiero reservar para hoy", LocalDateTime.of(2026, 12, 19, 12, 0))).isEmpty();
        assertThat(OpeningHours.answer("¿tienen parqueadero?", LocalDateTime.of(2026, 12, 19, 12, 0))).isEmpty();
    }

    @Test
    void jobQuestionsAreRecognized() {
        assertThat(MessageProcessingService.isJobInquiry("hola, ¿están contratando?")).isTrue();
        assertThat(MessageProcessingService.isJobInquiry("quiero dejar mi hoja de vida")).isTrue();
        assertThat(MessageProcessingService.isJobInquiry("salgo del trabajo a las 3, ¿alcanzo?")).isFalse();
    }

    @Test
    void aGeneralPriceQuestionSendsTheMenu() {
        assertThat(MessageProcessingService.isPriceListRequest("¿qué precios manejan?")).isTrue();
        assertThat(MessageProcessingService.isPriceListRequest("cuánto vale la comida allá")).isTrue();
        assertThat(MessageProcessingService.isPriceListRequest("¿cuánto vale la picada 3?")).isFalse();
    }

    @Test
    void atNightTheyNeverOpen() {
        LocalDateTime saturday = LocalDateTime.of(2026, 12, 19, 10, 0);
        assertThat(OpeningHours.answer("¿abren en la noche?", saturday)).hasValueSatisfying(a -> assertThat(a).contains("En la noche no atendemos"));
        assertThat(OpeningHours.answer("hay servicio de noche?", saturday)).hasValueSatisfying(a -> assertThat(a).contains("En la noche no atendemos"));
        assertThat(OpeningHours.answer("buenas noches, abren hoy?", saturday)).hasValueSatisfying(a -> assertThat(a).doesNotContain("En la noche"));
        assertThat(OpeningHours.answer("buenas noches", saturday)).isEmpty();
    }

    @Test
    void onlyDrinkPricesAndPicadaPortionsGoToTheOwner() {
        assertThat(MessageProcessingService.ownerOnlyQuestion("¿cuánto vale la cerveza?")).isEqualTo("PRECIO_BEBIDAS");
        assertThat(MessageProcessingService.ownerOnlyQuestion("¿para cuántos alcanza la picada 3?")).isEqualTo("PORCION_PICADA");
        assertThat(MessageProcessingService.ownerOnlyQuestion("picada 1 para 2 personas alcanza?")).isEqualTo("PORCION_PICADA");
        assertThat(MessageProcessingService.ownerOnlyQuestion("¿qué bebidas tienen?")).isNull();
        assertThat(MessageProcessingService.ownerOnlyQuestion("¿cuánto vale la picada 3?")).isNull();
        assertThat(MessageProcessingService.ownerOnlyQuestion("quiero reservar para 4 personas y una picada")).isNull();
        assertThat(MessageProcessingService.ownerOnlyQuestion("¿cuánto vale el tinto?")).isNull();
    }
}

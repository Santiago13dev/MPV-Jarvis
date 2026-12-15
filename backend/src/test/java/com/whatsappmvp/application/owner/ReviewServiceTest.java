package com.whatsappmvp.application.owner;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class ReviewServiceTest {

    @Test
    void readsThePollOptions() {
        assertThat(ReviewService.parse("⭐⭐⭐⭐⭐ Excelente").rating()).isEqualTo(5);
        assertThat(ReviewService.parse("⭐⭐⭐⭐ Buena").rating()).isEqualTo(4);
        assertThat(ReviewService.parse("⭐⭐⭐ Regular").rating()).isEqualTo(3);
        assertThat(ReviewService.parse("⭐⭐ Mala").rating()).isEqualTo(2);
        assertThat(ReviewService.parse("No pude ir").noShow()).isTrue();
    }

    @Test
    void readsTypedAnswers() {
        assertThat(ReviewService.parse("5").rating()).isEqualTo(5);
        assertThat(ReviewService.parse("4/5").rating()).isEqualTo(4);
        assertThat(ReviewService.parse("Excelente todo!!").rating()).isEqualTo(5);
        assertThat(ReviewService.parse("muy bien").rating()).isEqualTo(5);
        assertThat(ReviewService.parse("pésimo").rating()).isEqualTo(1);
        assertThat(ReviewService.parse("no fuimos al final").noShow()).isTrue();
    }

    @Test
    void anythingElseIsNotARatingSoTheBotHandlesItNormally() {
        assertThat(ReviewService.parse("quiero reservar para el sábado")).isNull();
        assertThat(ReviewService.parse("¿tienen parqueadero?")).isNull();
        assertThat(ReviewService.parse("hola")).isNull();
        assertThat(ReviewService.parse(null)).isNull();
    }

    @Test
    void readsTheReservationIdFromThePendingAction() {
        UUID id = UUID.randomUUID();
        assertThat(ReviewService.reservationId("{\"reservationId\":\"" + id + "\"}")).contains(id);
        assertThat(ReviewService.reservationId("{\"offer\":true}")).isEmpty();
    }

    @Test
    void weeklyReportQuestionsSkipRepeatsAndGreetings() {
        var out = OwnerDigestService.distinctQuestions(java.util.List.of(
                "¿Tienen menú vegano?", "tienen menu vegano", "hola", "¿Aceptan tarjeta de crédito?"), 6);
        assertThat(out).containsExactly("¿Tienen menú vegano?", "¿Aceptan tarjeta de crédito?");
    }
}

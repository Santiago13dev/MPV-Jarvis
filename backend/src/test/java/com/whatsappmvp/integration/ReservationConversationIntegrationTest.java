package com.whatsappmvp.integration;

import com.whatsappmvp.application.reservation.ReservationConversationService;
import com.whatsappmvp.application.reservation.ReservationConversationService.Kind;
import com.whatsappmvp.application.reservation.ReservationConversationService.Result;
import com.whatsappmvp.domain.enums.ConversationStatus;
import com.whatsappmvp.domain.enums.ReservationStatus;
import com.whatsappmvp.domain.enums.ReservationType;
import com.whatsappmvp.infrastructure.persistence.entity.ContactEntity;
import com.whatsappmvp.infrastructure.persistence.entity.ConversationEntity;
import com.whatsappmvp.infrastructure.persistence.entity.ReservationEntity;
import com.whatsappmvp.infrastructure.persistence.jpa.ContactJpaRepository;
import com.whatsappmvp.infrastructure.persistence.jpa.ConversationJpaRepository;
import com.whatsappmvp.infrastructure.persistence.jpa.ReservationJpaRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.TemporalAdjusters;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Flujo conversacional completo (lenguaje natural → borrador en BD → reserva real) contra PostgreSQL.
 * Verifica que el bot solo confirma cuando la reserva ya existe en la base de datos.
 */
@SpringBootTest
@EnabledIf("com.whatsappmvp.integration.PostgresTestBase#dockerAvailable")
class ReservationConversationIntegrationTest extends PostgresTestBase {

    private static final String[] MONTHS = {"enero", "febrero", "marzo", "abril", "mayo", "junio", "julio",
            "agosto", "septiembre", "octubre", "noviembre", "diciembre"};
    private static final AtomicLong PHONES = new AtomicLong(3_200_000_000L);

    @Autowired ReservationConversationService conversationService;
    @Autowired ContactJpaRepository contacts;
    @Autowired ConversationJpaRepository conversations;
    @Autowired ReservationJpaRepository reservations;
    @Autowired com.whatsappmvp.application.service.FaqMatchingService faqMatching;

    private ConversationEntity newConversation(String phone) {
        ContactEntity contact = contacts.save(ContactEntity.builder()
                .phone(phone).displayName("Cliente").lastSeen(LocalDateTime.now()).build());
        return conversations.save(ConversationEntity.builder()
                .contact(contact).status(ConversationStatus.AUTO).lastMessageAt(LocalDateTime.now()).build());
    }

    private Result say(ConversationEntity conv, String phone, String text, String waId) {
        return conversationService.handleText(conv, phone, text, waId);
    }

    /** Las dos primeras preguntas de toda reserva: persona natural / Policía y normal / VIP. */
    private Result answerOpeningQuestions(ConversationEntity conv, String phone, Result first, String waPrefix) {
        assertThat(first.kind()).isEqualTo(Kind.REPLY);
        assertThat(first.text()).contains("persona natural");
        Result type = say(conv, phone, "Persona natural", waPrefix + "-pt");
        assertThat(type.text()).contains("¿Qué tipo de reserva quieres?");
        return say(conv, phone, "Reserva normal", waPrefix + "-rt");
    }

    @Test
    void fullConversationCreatesARealReservationOnlyAfterTheCustomerConfirms() {
        String phone = String.valueOf(PHONES.incrementAndGet());
        ConversationEntity conv = newConversation(phone);
        LocalDate saturday = LocalDate.now(ZoneId.of("America/Bogota")).plusDays(1)
                .with(TemporalAdjusters.nextOrSame(DayOfWeek.SATURDAY)).plusWeeks(40);
        String dateText = "el " + saturday.getDayOfMonth() + " de " + MONTHS[saturday.getMonthValue() - 1];

        // 1) Solo dice la cantidad. Tras las preguntas de apertura el bot no vuelve a pedirla: pide el día
        Result r1 = answerOpeningQuestions(conv, phone, say(conv, phone, "Hola quiero reservar para 5", "wa-1"), "wa-1");
        assertThat(r1.kind()).isEqualTo(Kind.REPLY);
        assertThat(r1.text()).contains("qué día");
        assertThat(reservations.findUpcomingByPhone(phone, ReservationStatus.ACTIVE, LocalDate.now())).isEmpty();

        // 2) Da la fecha: el bot ofrece horarios REALES del backend
        Result r2 = say(conv, phone, dateText, "wa-2");
        assertThat(r2.text()).contains("tengo disponibilidad").contains("11:30 AM");

        // 3) Elige hora ("a las 12"): pregunta el motivo de la reserva
        Result r3 = say(conv, phone, "a las 12", "wa-3");
        assertThat(r3.text()).contains("motivo");

        // 3b) Sin celebración: pide el nombre
        Result r3b = say(conv, phone, "Solo guardar el espacio", "wa-3b");
        assertThat(r3b.text()).containsIgnoringCase("nombre");

        // 4) Da el nombre: resumen con el precio calculado por el backend, todavía SIN reserva
        Result r4 = say(conv, phone, "Kevin Perez", "wa-4");
        assertThat(r4.text()).contains("12:00 PM").contains("5 personas").contains("Sin costo").contains("¿Deseas continuar?");
        assertThat(reservations.findUpcomingByPhone(phone, ReservationStatus.ACTIVE, LocalDate.now())).isEmpty();

        // 5) Confirma: ahora sí existe en PostgreSQL y el mensaje trae el número de reserva
        Result r5 = say(conv, phone, "sí", "wa-5");
        assertThat(r5.text()).contains("Registré tu reserva").contains("#");

        List<ReservationEntity> saved = reservations.findUpcomingByPhone(phone, ReservationStatus.ACTIVE, LocalDate.now());
        assertThat(saved).hasSize(1);
        ReservationEntity r = saved.get(0);
        // Reserva normal sin celebración: es gratis y queda confirmada de una vez
        assertThat(r.getStatus()).isEqualTo(ReservationStatus.CONFIRMED);
        assertThat(r.getReservationType()).isEqualTo(ReservationType.NORMAL);
        assertThat(r.getPartySize()).isEqualTo(5);
        assertThat(r.getSlotDate()).isEqualTo(saturday);
        assertThat(r.getCustomerName()).isEqualTo("Kevin Perez");
        assertThat(r.getTotalPrice()).isEqualByComparingTo("0");
        assertThat(r5.text()).contains("#" + r.getReservationNumber());
    }

    @Test
    void aClosedDayIsExplainedInHumanLanguage() {
        String phone = String.valueOf(PHONES.incrementAndGet());
        ConversationEntity conv = newConversation(phone);

        Result r = answerOpeningQuestions(conv, phone, say(conv, phone, "quiero reservar el lunes para 4", "wa-closed"), "wa-closed");
        assertThat(r.kind()).isEqualTo(Kind.REPLY);
        // Los días de servicio salen de la configuración del restaurante: se verifica el sentido, no la lista exacta
        assertThat(r.text()).contains("no tenemos servicio").contains("sábado");
        assertThat(reservations.findUpcomingByPhone(phone, ReservationStatus.ACTIVE, LocalDate.now())).isEmpty();
    }

    @Test
    void aGeneralQuestionIsNotHandledByTheReservationEngine() {
        String phone = String.valueOf(PHONES.incrementAndGet());
        ConversationEntity conv = newConversation(phone);
        assertThat(say(conv, phone, "¿Tienen parqueadero?", "wa-q").kind()).isEqualTo(Kind.NOT_HANDLED);
    }

    @Test
    void aQuestionInTheMiddleOfABookingKeepsTheDraft() {
        String phone = String.valueOf(PHONES.incrementAndGet());
        ConversationEntity conv = newConversation(phone);
        say(conv, phone, "quiero reservar para 4", "wa-m1");

        Result q = say(conv, phone, "¿Tienen parqueadero?", "wa-m2");
        assertThat(q.kind()).isEqualTo(Kind.QUESTION_WITH_REMINDER);
        assertThat(q.text()).contains("¿Seguimos con tu reserva?");
        assertThat(conversationService.hasActiveDraft(conv)).isTrue();
    }

    @Test
    void cancellingAnExistingReservationAsksForConfirmationAndReleasesIt() {
        String phone = String.valueOf(PHONES.incrementAndGet());
        ConversationEntity conv = newConversation(phone);
        LocalDate saturday = LocalDate.now(ZoneId.of("America/Bogota")).plusDays(1)
                .with(TemporalAdjusters.nextOrSame(DayOfWeek.SATURDAY)).plusWeeks(41);
        String dateText = "el " + saturday.getDayOfMonth() + " de " + MONTHS[saturday.getMonthValue() - 1];

        Result motive = answerOpeningQuestions(conv, phone,
                say(conv, phone, "Quiero reservar para 3 personas " + dateText + " a las 12 a nombre de Laura Gomez", "wa-c1"),
                "wa-c1");
        assertThat(motive.text()).contains("motivo");
        Result summary = say(conv, phone, "Solo guardar el espacio", "wa-c1b");
        assertThat(summary.text()).contains("Laura Gomez").contains("¿Deseas continuar?");
        Result confirm = say(conv, phone, "sí", "wa-c2");
        assertThat(confirm.text()).contains("Registré tu reserva");

        Result ask = say(conv, phone, "Quiero cancelar mi reserva", "wa-c3");
        assertThat(ask.text()).contains("¿Confirmas que quieres cancelar");

        Result done = say(conv, phone, "sí", "wa-c4");
        assertThat(done.text()).contains("cancelé tu reserva");
        assertThat(reservations.findUpcomingByPhone(phone, ReservationStatus.ACTIVE, LocalDate.now())).isEmpty();
    }

    @Test
    void aTimeOutsideReservationHoursIsOfferedAlternativesAndInsistingGoesToTheOwner() {
        String phone = String.valueOf(PHONES.incrementAndGet());
        ConversationEntity conv = newConversation(phone);
        LocalDate saturday = LocalDate.now(ZoneId.of("America/Bogota")).plusDays(1)
                .with(TemporalAdjusters.nextOrSame(DayOfWeek.SATURDAY)).plusWeeks(42);
        String dateText = "el " + saturday.getDayOfMonth() + " de " + MONTHS[saturday.getMonthValue() - 1];

        Result offer = answerOpeningQuestions(conv, phone,
                say(conv, phone, "Quiero reservar para 4 personas " + dateText + " a las 6 pm", "wa-oh1"), "wa-oh1");
        assertThat(offer.text()).contains("Las reservas las tomamos en estos horarios").contains("6:00 PM")
                .contains("encargado");
        assertThat(conversations.findById(conv.getId()).orElseThrow().getStatus()).isEqualTo(ConversationStatus.AUTO);

        // Insiste con la misma hora: lo atiende el dueño
        Result handoff = say(conv, phone, "a las 6 pm por favor", "wa-oh2");
        assertThat(handoff.text()).contains("encargado");
        assertThat(conversations.findById(conv.getId()).orElseThrow().getStatus())
                .isEqualTo(ConversationStatus.HUMAN_TAKEOVER);
    }

    @Test
    void aGreetingOrOtraHoraInTheMiddleOfTheReservationIsAnsweredWithoutTheAi() {
        String phone = String.valueOf(PHONES.incrementAndGet());
        ConversationEntity conv = newConversation(phone);
        LocalDate saturday = LocalDate.now(ZoneId.of("America/Bogota")).plusDays(1)
                .with(TemporalAdjusters.nextOrSame(DayOfWeek.SATURDAY)).plusWeeks(41);
        String dateText = "el " + saturday.getDayOfMonth() + " de " + MONTHS[saturday.getMonthValue() - 1];
        answerOpeningQuestions(conv, phone, say(conv, phone, "quiero reservar para 4", "g-1"), "g-1");
        Result slots = say(conv, phone, dateText, "g-2");
        assertThat(slots.text()).contains("tengo disponibilidad").contains("Otro horario");
        assertThat(slots.poll().options()).contains("Otro horario 🙋");

        // "hola" a mitad de la reserva: saluda y retoma (antes caía en la IA)
        Result hello = say(conv, phone, "hola", "g-3");
        assertThat(hello.kind()).isEqualTo(Kind.REPLY);
        assertThat(hello.text()).startsWith("¡Hola!").contains("¿A qué hora");

        // "otra hora": le pide la hora que necesita (antes caía en la IA)
        Result other = say(conv, phone, "Otro horario 🙋", "g-4");
        assertThat(other.kind()).isEqualTo(Kind.REPLY);
        assertThat(other.text()).contains("¿A qué hora te gustaría?").contains("encargado");

        // Una hora por fuera de los horarios: pasa directo al encargado
        Result late = say(conv, phone, "a las 6 pm", "g-5");
        assertThat(late.text()).contains("encargado");
        assertThat(conversations.findById(conv.getId()).orElseThrow().getStatus())
                .isEqualTo(ConversationStatus.HUMAN_TAKEOVER);
    }

    @Test
    void reservationsAreOnlyOnTheListedDaysAndOtroDiaGoesStraightToTheOwner() {
        String phone = String.valueOf(PHONES.incrementAndGet());
        ConversationEntity conv = newConversation(phone);
        Result askDay = answerOpeningQuestions(conv, phone, say(conv, phone, "quiero reservar para 6", "d-1"), "d-1");
        assertThat(askDay.text()).contains("únicamente").contains("Otro día");
        assertThat(askDay.poll().options()).last().isEqualTo("Otro día 🙋");

        Result handoff = say(conv, phone, "Otro día 🙋", "d-2");
        assertThat(handoff.text()).contains("encargado");
        assertThat(conversations.findById(conv.getId()).orElseThrow().getStatus())
                .isEqualTo(ConversationStatus.HUMAN_TAKEOVER);
    }

    @Test
    void daviplataIsAcceptedWithTheSameNumberAsNequi() {
        assertThat(faqMatching.findMatch("¿reciben daviplata?"))
                .hasValueSatisfying(a -> assertThat(a).contains("Daviplata").contains("314 261 7362"));
    }

    @Test
    void theMenuFaqsAnswerDishesAndPricesWithoutTheAi() {
        assertThat(faqMatching.findMatch("¿cuánto vale el chicharrón?")).hasValueSatisfying(a -> assertThat(a).contains("$40.000"));
        assertThat(faqMatching.findMatch("tienen picadas para compartir?")).hasValueSatisfying(a -> assertThat(a).contains("Picada 3"));
        assertThat(faqMatching.findMatch("¿tienen pollo?")).hasValueSatisfying(a -> assertThat(a).contains("Pechuga"));
        assertThat(faqMatching.findMatch("hay churrasco?")).hasValueSatisfying(a -> assertThat(a).contains("Churrasco"));
        assertThat(faqMatching.findMatch("qué me recomiendan")).hasValueSatisfying(a -> assertThat(a).contains("Tricerdo"));
        assertThat(faqMatching.findMatch("¿tienen menú infantil?")).hasValueSatisfying(a -> assertThat(a).contains("Nuggets"));
        assertThat(faqMatching.findMatch("¿cuánto se demora la comida?")).hasValueSatisfying(a -> assertThat(a).contains("10 minutos"));
        assertThat(faqMatching.findMatch("¿y si llueve?")).hasValueSatisfying(a -> assertThat(a).contains("zona cubierta"));
        assertThat(faqMatching.findMatch("¿se puede fumar?")).hasValueSatisfying(a -> assertThat(a).contains("fumar"));
        assertThat(faqMatching.findMatch("¿cobran entrada?")).hasValueSatisfying(a -> assertThat(a).contains("No cobramos entrada"));
        assertThat(faqMatching.findMatch("¿se puede dividir la cuenta?")).hasValueSatisfying(a -> assertThat(a).contains("dividir"));
        assertThat(faqMatching.findMatch("¿qué tienen de tomar?")).hasValueSatisfying(a -> assertThat(a).contains("limonada"));
        assertThat(faqMatching.findMatch("¿tienen mariscos?")).hasValueSatisfying(a -> assertThat(a).contains("no manejamos"));
        // "buenas noches" no es la FAQ de Navidad ni "el barrio" la del barril
        assertThat(faqMatching.findMatch("buenas noches")).isEmpty();
        assertThat(faqMatching.findMatch("¿tienen zona de juegos para niños?")).hasValueSatisfying(a -> assertThat(a).contains("parque adaptado"));
        assertThat(faqMatching.findMatch("¿hay donde tomarse fotos?")).hasValueSatisfying(a -> assertThat(a).contains("fotos"));
        assertThat(faqMatching.findMatch("¿son los del tobogán de colores?")).hasValueSatisfying(a -> assertThat(a).contains("no somos el restaurante del tobogán"));
        assertThat(faqMatching.findMatch("¿tienen promociones?")).hasValueSatisfying(a -> assertThat(a).contains("redes sociales"));
        assertThat(faqMatching.findMatch("¿venden bonos de regalo?")).hasValueSatisfying(a -> assertThat(a).contains("no manejamos bonos"));
        assertThat(faqMatching.findMatch("¿hacen eventos privados?")).hasValueSatisfying(a -> assertThat(a).contains("VIP"));
        assertThat(faqMatching.findMatch("¿atienden de noche?")).hasValueSatisfying(a -> assertThat(a).contains("En la noche no atendemos"));
        assertThat(faqMatching.findMatch("¿hay prepagos?")).hasValueSatisfying(a -> assertThat(a).contains("no hay servicio de chicas"));
    }
}

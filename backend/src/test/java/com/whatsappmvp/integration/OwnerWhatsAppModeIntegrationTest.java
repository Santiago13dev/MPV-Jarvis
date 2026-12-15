package com.whatsappmvp.integration;

import com.whatsappmvp.application.owner.OwnerRelayService;
import com.whatsappmvp.application.reservation.Actor;
import com.whatsappmvp.application.service.ReservationService;
import com.whatsappmvp.domain.enums.CelebrationType;
import com.whatsappmvp.domain.enums.ReservationStatus;
import com.whatsappmvp.domain.enums.ReservationType;
import com.whatsappmvp.infrastructure.persistence.jpa.ReservationJpaRepository;
import com.whatsappmvp.application.service.HumanTransferService;
import com.whatsappmvp.domain.enums.ConversationStatus;
import com.whatsappmvp.domain.enums.MessageDirection;
import com.whatsappmvp.domain.enums.MessageType;
import com.whatsappmvp.domain.enums.ProcessedBy;
import com.whatsappmvp.infrastructure.client.WhatsAppServiceClient;
import com.whatsappmvp.infrastructure.persistence.entity.ContactEntity;
import com.whatsappmvp.infrastructure.persistence.entity.ConversationEntity;
import com.whatsappmvp.infrastructure.persistence.entity.MessageEntity;
import com.whatsappmvp.infrastructure.persistence.jpa.BusinessConfigJpaRepository;
import com.whatsappmvp.infrastructure.persistence.jpa.ContactJpaRepository;
import com.whatsappmvp.infrastructure.persistence.jpa.ConversationJpaRepository;
import com.whatsappmvp.infrastructure.persistence.jpa.MessageJpaRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.data.domain.PageRequest;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.temporal.TemporalAdjusters;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.timeout;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.verify;

/**
 * El dueño atiende por WhatsApp contra PostgreSQL real: aviso con número de chat, reenvío de sus
 * respuestas al cliente, elección de chat al responder un aviso, #fin y #hoy.
 * WhatsApp está simulado: se verifica qué se le envía a quién.
 */
@SpringBootTest
@EnabledIf("com.whatsappmvp.integration.PostgresTestBase#dockerAvailable")
class OwnerWhatsAppModeIntegrationTest extends PostgresTestBase {

    private static final String OWNER = "573142617362";
    private static final String OWNER_JID = OWNER + "@s.whatsapp.net";
    private static final AtomicLong PHONES = new AtomicLong(573_150_000_000L);

    @MockBean WhatsAppServiceClient whatsApp;

    @Autowired OwnerRelayService ownerRelay;
    @Autowired HumanTransferService humanTransfer;
    @Autowired BusinessConfigJpaRepository configs;
    @Autowired ContactJpaRepository contacts;
    @Autowired ConversationJpaRepository conversations;
    @Autowired MessageJpaRepository messages;
    @Autowired TransactionTemplate tx;
    @Autowired ReservationService reservationService;
    @Autowired ReservationJpaRepository reservations;
    @Autowired com.whatsappmvp.application.owner.OwnerScheduledJobs jobs;
    @Autowired com.whatsappmvp.application.owner.ReviewService reviewService;
    @Autowired com.whatsappmvp.application.owner.OwnerDigestService digest;
    @Autowired com.whatsappmvp.adapter.in.web.TodayController todayController;
    @Autowired com.whatsappmvp.adapter.in.web.ConversationController conversationController;
    @Autowired com.whatsappmvp.infrastructure.persistence.jpa.FaqJpaRepository faqs;
    @Autowired com.whatsappmvp.application.service.FaqMatchingService faqMatching;

    @BeforeEach
    void ownerConfigured() {
        reset(whatsApp);
        var cfg = configs.findFirstByOrderByCreatedAtAsc().orElseThrow();
        cfg.setAdminPhone(OWNER);
        cfg.setOwnerActiveConversationId(null);
        configs.save(cfg);
    }

    private ConversationEntity customer(String name, String lastMessage) {
        String phone = String.valueOf(PHONES.incrementAndGet());
        ContactEntity contact = contacts.save(ContactEntity.builder()
                .phone(phone).displayName(name).lastSeen(LocalDateTime.now()).build());
        ConversationEntity conv = conversations.save(ConversationEntity.builder()
                .contact(contact).status(ConversationStatus.AUTO).remoteJid(phone + "@s.whatsapp.net")
                .lastMessageAt(LocalDateTime.now()).build());
        messages.save(MessageEntity.builder().conversation(conv).direction(MessageDirection.INBOUND)
                .content(lastMessage).messageType(MessageType.TEXT).build());
        return conv;
    }

    /** Transfiere como lo hace el pipeline: dentro de una transacción (el aviso sale después del commit). */
    private ConversationEntity transfer(ConversationEntity conv, String reason, String lastMessage) {
        tx.executeWithoutResult(s -> {
            ConversationEntity c = conversations.findWithContactById(conv.getId()).orElseThrow();
            humanTransfer.transferToHuman(c, reason, lastMessage);
        });
        return conversations.findWithContactById(conv.getId()).orElseThrow();
    }

    private String lastTextTo(String jid) {
        ArgumentCaptor<String> text = ArgumentCaptor.forClass(String.class);
        verify(whatsApp, atLeastOnce()).sendText(eq(jid), text.capture());
        List<String> all = text.getAllValues();
        return all.get(all.size() - 1);
    }

    private void ownerSays(String text, String quoted) {
        ownerRelay.handleOwnerMessage(OWNER_JID, text, quoted, "owner-" + UUID.randomUUID(), MessageType.TEXT);
    }

    @Test
    void theOwnerIsRecognizedEvenWhenWhatsAppHidesTheNumber() {
        assertThat(ownerRelay.isOwner(OWNER, null)).isTrue();
        assertThat(ownerRelay.isOwner("3142617362", null)).isTrue();
        assertThat(ownerRelay.isOwner("98765432101234", OWNER)).isTrue();   // @lid + número real
        assertThat(ownerRelay.isOwner("573001112233", null)).isFalse();
    }

    @Test
    void aTransferReachesTheOwnerWithChatNumberReasonAndContext() {
        ConversationEntity conv = transfer(customer("Juana", "quiero hablar con alguien por favor"),
                "KEYWORD", "quiero hablar con alguien por favor");

        assertThat(conv.getStatus()).isEqualTo(ConversationStatus.HUMAN_TAKEOVER);
        assertThat(conv.getHandoffNumber()).isNotNull();
        String notice = lastTextTo(OWNER_JID);
        assertThat(notice)
                .contains("Chat #" + conv.getHandoffNumber())
                .contains("Juana")
                .contains("Pidió hablar con una persona")
                .contains("quiero hablar con alguien")
                .contains("#fin");
    }

    @Test
    void whatTheOwnerWritesGoesToTheCustomerFromTheRestaurantNumber() {
        ConversationEntity conv = transfer(customer("Pedro", "necesito un asesor"), "KEYWORD", "necesito un asesor");
        String customerJid = conv.getRemoteJid();

        ownerSays("Hola Pedro, soy el dueño. ¿En qué te ayudo?", null);

        verify(whatsApp).sendText(customerJid, "Hola Pedro, soy el dueño. ¿En qué te ayudo?");
        List<MessageEntity> recent = messages.findRecent(conv.getId(), PageRequest.of(0, 1));
        assertThat(recent.get(0).getProcessedBy()).isEqualTo(ProcessedBy.HUMAN);
        assertThat(recent.get(0).getDirection()).isEqualTo(MessageDirection.OUTBOUND);
    }

    @Test
    void replyingToANoticeChoosesThatCustomerEvenIfAnotherChatIsActive() {
        ConversationEntity first = transfer(customer("Ana", "asesor"), "KEYWORD", "asesor");
        ConversationEntity second = transfer(customer("Luis", "quiero un asesor"), "KEYWORD", "quiero un asesor");

        // El segundo aviso no le cambia el chat activo al dueño: le explica cómo responderle
        assertThat(lastTextTo(OWNER_JID)).contains("desliza este mensaje");

        ownerSays("Hola Luis", "🙋 Cliente necesita atención — Chat #" + second.getHandoffNumber());
        verify(whatsApp).sendText(second.getRemoteJid(), "Hola Luis");
        verify(whatsApp, never()).sendText(first.getRemoteJid(), "Hola Luis");

        // "#número texto" también elige el chat
        ownerSays("#" + first.getHandoffNumber() + " Hola Ana", null);
        verify(whatsApp).sendText(first.getRemoteJid(), "Hola Ana");
    }

    @Test
    void finGivesTheChatBackToTheBot() {
        ConversationEntity conv = transfer(customer("Marta", "queja"), "KEYWORD", "queja");

        ownerSays("#fin", null);

        assertThat(conversations.findById(conv.getId()).orElseThrow().getStatus()).isEqualTo(ConversationStatus.AUTO);
        assertThat(lastTextTo(OWNER_JID)).contains("El bot vuelve a atender").contains("Marta");
        assertThat(configs.findFirstByOrderByCreatedAtAsc().orElseThrow().getOwnerActiveConversationId()).isNull();
    }

    @Test
    void customerMessagesDuringTheHandoffAreForwardedToTheOwner() {
        ConversationEntity conv = transfer(customer("Sofía", "asesor"), "KEYWORD", "asesor");
        reset(whatsApp);

        tx.executeWithoutResult(s -> ownerRelay.forwardCustomerMessage(
                conversations.findWithContactById(conv.getId()).orElseThrow(), "¿Me puedes llamar?", MessageType.TEXT));

        assertThat(lastTextTo(OWNER_JID)).contains("Sofía").contains("Chat #" + conv.getHandoffNumber())
                .contains("¿Me puedes llamar?");
    }

    @Test
    void commandsAnswerTheOwnerAndNeverReachACustomer() {
        ownerSays("#hoy", null);
        assertThat(lastTextTo(OWNER_JID)).contains("Reservas de hoy");

        ownerSays("#chats", null);
        ownerSays("#ayuda", null);
        assertThat(lastTextTo(OWNER_JID)).contains("#fin").contains("#hoy");

        verify(whatsApp, never()).sendText(org.mockito.ArgumentMatchers.argThat(j -> !OWNER_JID.equals(j)), anyString());
    }

    @Test
    void aReservationMadeByACustomerReachesTheOwnerAndHeCanApproveThePaymentFromWhatsApp() {
        LocalDate saturday = LocalDate.now(ZoneId.of("America/Bogota")).plusDays(1)
                .with(TemporalAdjusters.nextOrSame(DayOfWeek.SATURDAY)).plusWeeks(45);
        String phone = String.valueOf(PHONES.incrementAndGet());
        var outcome = reservationService.create(new ReservationService.CreateCommand("Camila Ruiz", phone, null,
                ReservationType.NORMAL, saturday, LocalTime.of(12, 0), 6, null, null, UUID.randomUUID().toString(),
                CelebrationType.BIRTHDAY_FEMALE, 1, ReservationStatus.PAYMENT_PENDING, Actor.customer(phone)));
        long number = outcome.reservation().getReservationNumber();

        // La copia sale después del commit, en otro hilo
        verify(whatsApp, timeout(5000)).sendText(eq(OWNER_JID),
                argThat(t -> t.contains("Nueva reserva #" + number) && t.contains("Camila Ruiz") && t.contains("6 personas")));

        ownerSays("#aprobar " + number, null);

        assertThat(reservations.findById(outcome.reservation().getId()).orElseThrow().getStatus())
                .isEqualTo(ReservationStatus.CONFIRMED);
        assertThat(lastTextTo(OWNER_JID)).contains("confirmada").contains("Camila Ruiz");
        // Y el cliente recibe su confirmación (aviso existente)
        verify(whatsApp, timeout(5000)).sendText(eq(phone + "@s.whatsapp.net"), argThat(t -> t.contains("confirmada")));

        // Aprobar algo que no existe no rompe nada
        ownerSays("#aprobar 999999999", null);
        assertThat(lastTextTo(OWNER_JID)).contains("No encuentro la reserva");
    }

    @Test
    void customersGetOneReminderTheDayBefore() {
        LocalDate saturday = LocalDate.now(ZoneId.of("America/Bogota")).plusDays(1)
                .with(TemporalAdjusters.nextOrSame(DayOfWeek.SATURDAY)).plusWeeks(47);
        String phone = String.valueOf(PHONES.incrementAndGet());
        var outcome = reservationService.create(new ReservationService.CreateCommand("Diego Mora", phone, null,
                ReservationType.NORMAL, saturday, LocalTime.of(12, 30), 3, null, null, UUID.randomUUID().toString(),
                CelebrationType.NONE, 0, null, Actor.admin("test")));
        reset(whatsApp);

        assertThat(jobs.sendRemindersFor(saturday)).isEqualTo(1);
        verify(whatsApp).sendText(eq(phone + "@s.whatsapp.net"), argThat(t ->
                t.contains("Te recordamos tu reserva *#" + outcome.reservation().getReservationNumber())
                        && t.contains("Diego") && t.contains("cancelar mi reserva")));

        // Una sola vez: la siguiente pasada no lo repite
        assertThat(jobs.sendRemindersFor(saturday)).isZero();
    }

    /** Cliente con chat y una reserva confirmada (gratis) para ese sábado. */
    private ReservationEntityAndChat visited(String name, int weeksAhead) {
        LocalDate saturday = LocalDate.now(ZoneId.of("America/Bogota")).plusDays(1)
                .with(TemporalAdjusters.nextOrSame(DayOfWeek.SATURDAY)).plusWeeks(weeksAhead);
        ConversationEntity conv = customer(name, "gracias");
        String phone = conv.getContact().getPhone();
        var r = reservationService.create(new ReservationService.CreateCommand(name, phone, null,
                ReservationType.NORMAL, saturday, LocalTime.of(12, 0), 4, null, conv.getId(), UUID.randomUUID().toString(),
                CelebrationType.NONE, 0, null, Actor.admin("test"))).reservation();
        return new ReservationEntityAndChat(r.getId(), conv, saturday);
    }

    private record ReservationEntityAndChat(UUID reservationId, ConversationEntity conv, LocalDate date) {}

    private java.util.Optional<String> customerAnswers(ConversationEntity conv, String text) {
        return tx.execute(s -> reviewService.handleAnswer(conversations.findWithContactById(conv.getId()).orElseThrow(), text));
    }

    @Test
    void aHappyCustomerIsAskedForAGoogleReview() {
        var cfg = configs.findFirstByOrderByCreatedAtAsc().orElseThrow();
        cfg.setGoogleReviewUrl("https://g.page/r/bendito/review");
        configs.save(cfg);
        var v = visited("Valentina", 49);
        reset(whatsApp);

        assertThat(reviewService.requestReviewsFor(v.date())).isEqualTo(1);
        verify(whatsApp).sendPoll(eq(v.conv().getRemoteJid()), argThat(q -> q.contains("¿Cómo te fue ayer")),
                argThat(o -> o.size() == 5 && o.get(4).equals("No pude ir")), eq(1));
        assertThat(conversations.findById(v.conv().getId()).orElseThrow().getPendingAction()).isEqualTo("REVIEW_REQUESTED");
        assertThat(reviewService.requestReviewsFor(v.date())).isZero();   // una sola vez

        assertThat(customerAnswers(v.conv(), "⭐⭐⭐⭐⭐ Excelente")).hasValueSatisfying(t ->
                assertThat(t).contains("reseña en Google").contains("https://g.page/r/bendito/review"));
        var r = reservations.findById(v.reservationId()).orElseThrow();
        assertThat(r.getReviewRating()).isEqualTo((short) 5);
        assertThat(conversations.findById(v.conv().getId()).orElseThrow().getPendingAction()).isNull();
    }

    @Test
    void anUnhappyCustomerIsHeardAndTheOwnerGetsTheComplaintNotGoogle() {
        var v = visited("Mateo", 50);
        reviewService.requestReviewsFor(v.date());
        reset(whatsApp);

        assertThat(customerAnswers(v.conv(), "⭐⭐ Mala")).hasValueSatisfying(t ->
                assertThat(t).contains("¿Nos cuentas qué pasó?").doesNotContain("Google"));
        assertThat(lastTextTo(OWNER_JID)).contains("Calificación 2/5").contains("Mateo");

        assertThat(customerAnswers(v.conv(), "La comida llegó fría")).hasValueSatisfying(t ->
                assertThat(t).contains("encargado"));
        assertThat(lastTextTo(OWNER_JID)).contains("La comida llegó fría");
        assertThat(reservations.findById(v.reservationId()).orElseThrow().getReviewComment()).isEqualTo("La comida llegó fría");

        // Y aparece en el reporte semanal
        assertThat(digest.weeklyReport(v.date(), v.date())).contains("Calificaciones: ").contains("con 3 o menos");
    }

    @Test
    void ifTheCustomerWritesSomethingElseTheSurveyIsDroppedAndTheBotAnswersNormally() {
        var v = visited("Lucía", 51);
        reviewService.requestReviewsFor(v.date());

        assertThat(customerAnswers(v.conv(), "quiero reservar otra vez para el sábado")).isEmpty();
        assertThat(conversations.findById(v.conv().getId()).orElseThrow().getPendingAction()).isNull();
    }

    @Test
    void noShowsAreRecordedForTheWeeklyReport() {
        var v = visited("Andrés", 52);
        reviewService.requestReviewsFor(v.date());

        assertThat(customerAnswers(v.conv(), "No pude ir")).hasValueSatisfying(t -> assertThat(t).contains("otra ocasión"));
        assertThat(reservations.findById(v.reservationId()).orElseThrow().getAttended()).isFalse();
        assertThat(digest.weeklyReport(v.date(), v.date())).contains("No llegaron");
    }

    @Test
    void theTodayScreenBringsWaitingChatsAndRatingsInOneCall() {
        ConversationEntity waiting = transfer(customer("Carolina", "necesito un asesor"), "KEYWORD", "necesito un asesor");
        var v = visited("Esteban", 53);
        reviewService.requestReviewsFor(v.date());
        customerAnswers(v.conv(), "5");

        var body = todayController.today().getBody().getData();

        assertThat(body.waitingChats()).anySatisfy(c -> {
            assertThat(c.conversationId()).isEqualTo(waiting.getId());
            assertThat(c.handoffNumber()).isEqualTo(waiting.getHandoffNumber());
            assertThat(c.name()).isEqualTo("Carolina");
        });
        assertThat(body.tomorrow()).isNotNull();
        assertThat(body.reservations()).isNotNull();
    }

    @Test
    void aQuestionTheBotDidNotKnowIsAnsweredByTheOwnerAndLearnedWithGuardar() {
        ConversationEntity conv = transfer(customer("Paula", "¿tienen aguapanela con queso?"),
                "SIN_RESPUESTA", "¿tienen aguapanela con queso?");
        String notice = lastTextTo(OWNER_JID);
        assertThat(notice).contains("no sabe responder").contains("#guardar");

        ownerSays("Sí, la aguapanela con queso cuesta $6.000 ☕", null);
        assertThat(lastTextTo(conv.getRemoteJid())).isEqualTo("Sí, la aguapanela con queso cuesta $6.000 ☕");

        ownerSays("#guardar", null);
        assertThat(lastTextTo(OWNER_JID)).contains("Aprendido").contains("aguapanela");
        assertThat(faqs.findAll()).anySatisfy(f -> {
            assertThat(f.getQuestion()).isEqualTo("¿tienen aguapanela con queso?");
            assertThat(f.getAnswer()).isEqualTo("Sí, la aguapanela con queso cuesta $6.000 ☕");
        });
        // La próxima vez la contesta el bot solo
        assertThat(faqMatching.findMatch("hola, ¿venden aguapanela?")).contains("Sí, la aguapanela con queso cuesta $6.000 ☕");
    }

    @Test
    void theChatListShowsTheLastMessageOfEachChat() {
        ConversationEntity conv = customer("Lucía", "hola");
        messages.save(MessageEntity.builder().conversation(conv).direction(MessageDirection.OUTBOUND)
                .content("¡Hola Lucía! ¿En qué te ayudo?").messageType(MessageType.TEXT)
                .processedBy(com.whatsappmvp.domain.enums.ProcessedBy.FAQ)
                .sentAt(LocalDateTime.now().plusSeconds(5)).build());

        var page = conversationController.list(0, 200, null, null).getBody().getData();

        assertThat(page.getContent()).anySatisfy(c -> {
            assertThat(c.getId()).isEqualTo(conv.getId());
            assertThat(c.getLastMessagePreview()).isEqualTo("¡Hola Lucía! ¿En qué te ayudo?");
            assertThat(c.getLastMessageDirection()).isEqualTo("OUTBOUND");
            assertThat(c.getLastMessageBy()).isEqualTo("FAQ");
        });
        assertThat(conversationController.get(conv.getId()).getBody().getData().getId()).isEqualTo(conv.getId());
    }

    @Test
    void withoutAnOpenChatTheOwnerGetsHelpInsteadOfALostMessage() {
        ownerSays("hola", null);
        assertThat(lastTextTo(OWNER_JID)).contains("No tienes ningún chat abierto");
    }
}

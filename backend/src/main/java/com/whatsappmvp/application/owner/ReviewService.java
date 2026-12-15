package com.whatsappmvp.application.owner;

import com.whatsappmvp.application.reservation.ReservationMessages;
import com.whatsappmvp.application.reservation.TextNormalizer;
import com.whatsappmvp.domain.enums.ConversationStatus;
import com.whatsappmvp.domain.enums.MessageDirection;
import com.whatsappmvp.domain.enums.MessageType;
import com.whatsappmvp.domain.enums.ProcessedBy;
import com.whatsappmvp.domain.enums.ReservationStatus;
import com.whatsappmvp.infrastructure.client.WhatsAppServiceClient;
import com.whatsappmvp.infrastructure.persistence.entity.BusinessConfigEntity;
import com.whatsappmvp.infrastructure.persistence.entity.ConversationEntity;
import com.whatsappmvp.infrastructure.persistence.entity.MessageEntity;
import com.whatsappmvp.infrastructure.persistence.entity.ReservationEntity;
import com.whatsappmvp.infrastructure.persistence.jpa.BusinessConfigJpaRepository;
import com.whatsappmvp.infrastructure.persistence.jpa.ContactJpaRepository;
import com.whatsappmvp.infrastructure.persistence.jpa.ConversationJpaRepository;
import com.whatsappmvp.infrastructure.persistence.jpa.MessageJpaRepository;
import com.whatsappmvp.infrastructure.persistence.jpa.ReservationJpaRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reseñas después de la visita.
 * <ol>
 *   <li>El día siguiente a una reserva confirmada se le pregunta al cliente cómo le fue (encuesta 1-5 + "No pude ir").</li>
 *   <li>4-5 estrellas → gracias + enlace de reseña en Google (si está configurado en el panel).</li>
 *   <li>1-3 → se le pregunta qué pasó y el dueño recibe la calificación y el comentario por WhatsApp.</li>
 *   <li>"No pude ir" → attended = false (para el reporte semanal).</li>
 * </ol>
 * El estado vive en conversations.pending_action (REVIEW_REQUESTED / REVIEW_COMMENT) con el id de la reserva.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ReviewService {

    public static final String ACTION_REVIEW = "REVIEW_REQUESTED";
    public static final String ACTION_COMMENT = "REVIEW_COMMENT";
    private static final String ACTION_ADVISOR_OFFER = "HUMAN_TRANSFER_OFFERED";

    static final List<String> OPTIONS = List.of(
            "⭐⭐⭐⭐⭐ Excelente", "⭐⭐⭐⭐ Buena", "⭐⭐⭐ Regular", "⭐⭐ Mala", "No pude ir");

    /** Pasado este tiempo sin respuesta, la encuesta se olvida y el chat sigue normal. */
    private static final Duration ANSWER_WINDOW = Duration.ofDays(3);

    private static final Pattern RESERVATION_ID = Pattern.compile("\"reservationId\"\\s*:\\s*\"([0-9a-fA-F-]{36})\"");
    private static final Pattern ONLY_DIGIT = Pattern.compile("^([1-5])(?:\\s*(?:/\\s*5|de 5|estrellas?))?$");

    private final ReservationJpaRepository reservationRepository;
    private final ContactJpaRepository contactRepository;
    private final ConversationJpaRepository conversationRepository;
    private final MessageJpaRepository messageRepository;
    private final BusinessConfigJpaRepository configRepository;
    private final WhatsAppServiceClient whatsApp;
    private final OwnerRelayService ownerRelay;
    private final ReservationMessages messages;
    private final TransactionTemplate transactionTemplate;
    private final Clock clock;

    // ── Pedir la reseña ──────────────────────────────────────────────────────

    /** Pide la reseña a cada reserva confirmada de ese día que aún no la tenga. Devuelve cuántas salieron. */
    public int requestReviewsFor(LocalDate date) {
        List<ReservationEntity> list;
        try {
            list = reservationRepository.findByDateAndStatuses(date, EnumSet.of(ReservationStatus.CONFIRMED));
        } catch (Exception e) {
            log.error("[Reviews] No se pudieron consultar las reservas del {}: {}", date, e.getMessage());
            return 0;
        }
        int sent = 0;
        for (ReservationEntity r : list) {
            if (r.getReviewRequestedAt() != null) continue;
            try {
                PendingPoll poll = transactionTemplate.execute(s -> prepare(r.getId()));
                if (poll == null) continue;
                whatsApp.sendPoll(poll.jid(), poll.question(), OPTIONS, 1);
                sent++;
            } catch (Exception e) {
                log.error("[Reviews] No se pudo pedir la reseña de la reserva #{}: {}", r.getReservationNumber(), e.getMessage());
            }
        }
        if (sent > 0) log.info("[Reviews] {} encuesta(s) de reseña enviadas para el {}", sent, date);
        return sent;
    }

    /** Marca la reserva, deja la conversación esperando la calificación y guarda la pregunta en el historial. */
    private PendingPoll prepare(UUID reservationId) {
        ReservationEntity r = reservationRepository.findById(reservationId).orElse(null);
        if (r == null || r.getReviewRequestedAt() != null) return null;

        ConversationEntity conv = contactRepository.findByPhone(r.getPhoneNumber())
                .flatMap(c -> conversationRepository.findByContactIdAndIsDeletedFalse(c.getId()))
                .orElse(null);
        // Sin chat (reserva creada en el panel para alguien que nunca escribió) no se molesta al cliente
        if (conv == null) {
            r.setReviewRequestedAt(LocalDateTime.now(clock));
            reservationRepository.save(r);
            return null;
        }
        // Si el dueño lo está atendiendo o el chat está a mitad de otra cosa, se intenta en la próxima pasada
        if (conv.getStatus() == ConversationStatus.HUMAN_TAKEOVER || busy(conv)) return null;

        r.setReviewRequestedAt(LocalDateTime.now(clock));
        reservationRepository.save(r);

        conv.setPendingAction(ACTION_REVIEW);
        conv.setPendingActionData("{\"reservationId\":\"" + r.getId() + "\"}");
        conv.setLastMessageAt(LocalDateTime.now(clock));
        conversationRepository.save(conv);

        String question = question(r);
        messageRepository.save(MessageEntity.builder()
                .conversation(conv)
                .direction(MessageDirection.OUTBOUND)
                .content(question + "\n" + String.join(" / ", OPTIONS))
                .messageType(MessageType.TEXT)
                .processedBy(ProcessedBy.SYSTEM)
                .status("SENT")
                .build());

        String jid = conv.getRemoteJid() != null && !conv.getRemoteJid().isBlank()
                ? conv.getRemoteJid() : OwnerText.toJid(r.getPhoneNumber());
        return new PendingPoll(jid, question);
    }

    /**
     * ¿El chat está esperando otra respuesta? La pregunta "¿necesitas un asesor?" que queda tras crear la reserva
     * se considera vieja después de 12 horas sin mensajes.
     */
    private boolean busy(ConversationEntity conv) {
        String action = conv.getPendingAction();
        if (action == null || action.isBlank()) return false;
        if (ACTION_ADVISOR_OFFER.equals(action) && conv.getLastMessageAt() != null
                && conv.getLastMessageAt().isBefore(LocalDateTime.now(clock).minusHours(12))) {
            return false;
        }
        return true;
    }

    String question(ReservationEntity r) {
        String first = r.getCustomerName() != null && !r.getCustomerName().isBlank()
                ? ", " + r.getCustomerName().trim().split("\\s+")[0] : "";
        return "👋 ¡Hola" + first + "! ¿Cómo te fue ayer en La Montaña del Bendito Chicharrón? "
                + "Tu opinión nos ayuda mucho 🙏";
    }

    // ── Respuesta del cliente (la llama el pipeline dentro de su transacción) ─

    public boolean isWaitingForReview(ConversationEntity conv) {
        return ACTION_REVIEW.equals(conv.getPendingAction()) || ACTION_COMMENT.equals(conv.getPendingAction());
    }

    /**
     * Procesa la respuesta a la encuesta. Devuelve el texto para el cliente, o vacío si el mensaje no era una
     * calificación (en ese caso se olvida la encuesta y el mensaje sigue el flujo normal del bot).
     */
    public Optional<String> handleAnswer(ConversationEntity conv, String content) {
        String action = conv.getPendingAction();
        ReservationEntity r = reservationId(conv.getPendingActionData())
                .flatMap(reservationRepository::findById).orElse(null);
        if (r == null || r.getReviewRequestedAt() == null
                || r.getReviewRequestedAt().isBefore(LocalDateTime.now(clock).minus(ANSWER_WINDOW))) {
            clear(conv);
            return Optional.empty();
        }

        if (ACTION_COMMENT.equals(action)) {
            if (content == null || content.isBlank()) return Optional.empty();
            r.setReviewComment(content.trim());
            reservationRepository.save(r);
            clear(conv);
            ownerRelay.notifyOwner("💬 *Comentario de " + name(r) + "* sobre su visita (" + r.getReviewRating()
                    + "/5, reserva #" + r.getReservationNumber() + "):\n\"" + content.trim() + "\"\n\n"
                    + "Si quieres responderle, escribe *#chats* o búscalo en el panel.");
            return Optional.of("Gracias por contarnos 🙏 Ya se lo pasé al encargado para que lo revise personalmente.");
        }

        Answer answer = parse(content);
        if (answer == null) {
            clear(conv);
            return Optional.empty();
        }
        if (answer.noShow()) {
            r.setAttended(false);
            reservationRepository.save(r);
            clear(conv);
            return Optional.of("¡Gracias por avisarnos! Te esperamos en otra ocasión 😊 "
                    + "Cuando quieras reservar de nuevo, escríbeme por aquí.");
        }

        r.setReviewRating((short) answer.rating());
        r.setAttended(true);
        reservationRepository.save(r);

        if (answer.rating() >= 4) {
            clear(conv);
            String url = configRepository.findFirstByOrderByCreatedAtAsc()
                    .map(BusinessConfigEntity::getGoogleReviewUrl).filter(u -> u != null && !u.isBlank()).orElse(null);
            return Optional.of(url != null
                    ? "¡Qué alegría! 🙌 Gracias por visitarnos.\n\n¿Nos regalas una reseña en Google? "
                    + "Toma un minuto y nos ayuda muchísimo 🙏\n" + url
                    : "¡Qué alegría! 🙌 Gracias por visitarnos. ¡Te esperamos pronto!");
        }

        conv.setPendingAction(ACTION_COMMENT);
        conversationRepository.save(conv);
        ownerRelay.notifyOwner("⚠️ *Calificación " + answer.rating() + "/5* de " + name(r) + " · "
                + OwnerText.prettyPhone(r.getPhoneNumber()) + "\nReserva #" + r.getReservationNumber() + " del "
                + messages.date(r.getSlotDate()) + ", " + r.getPartySize() + " personas.\n"
                + "Le pregunté qué pasó; te reenvío su respuesta.");
        return Optional.of("Lamentamos que no haya sido la experiencia que esperabas 🙏 "
                + "¿Nos cuentas qué pasó? El encargado lo va a revisar personalmente.");
    }

    private void clear(ConversationEntity conv) {
        conv.setPendingAction(null);
        conv.setPendingActionData(null);
        conversationRepository.save(conv);
    }

    private static String name(ReservationEntity r) {
        return r.getCustomerName() != null && !r.getCustomerName().isBlank() ? r.getCustomerName().trim() : "Un cliente";
    }

    static Optional<UUID> reservationId(String data) {
        if (data == null) return Optional.empty();
        Matcher m = RESERVATION_ID.matcher(data);
        if (!m.find()) return Optional.empty();
        try {
            return Optional.of(UUID.fromString(m.group(1)));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    /** Calificación a partir de la encuesta ("⭐⭐⭐⭐ Buena"), un número ("5", "4/5") o una palabra ("excelente"). */
    static Answer parse(String raw) {
        if (raw == null || raw.isBlank()) return null;
        String n = TextNormalizer.normalize(raw);
        if (n.contains("no pude") || n.contains("no fui") || n.contains("no fuimos") || n.contains("no asisti")
                || n.contains("no pudimos")) {
            return new Answer(0, true);
        }
        int stars = (int) raw.codePoints().filter(cp -> cp == 0x2B50).count();   // ⭐
        if (stars >= 1 && stars <= 5) return new Answer(stars, false);

        Matcher digit = ONLY_DIGIT.matcher(n);
        if (digit.matches()) return new Answer(Integer.parseInt(digit.group(1)), false);

        if (n.length() > 40) return null;   // un mensaje largo no es una calificación
        if (n.matches(".*\\b(excelente|espectacular|increible|perfecto|muy bien|super bien|delicioso)\\b.*")) return new Answer(5, false);
        if (n.matches(".*\\b(buena|bueno|bien|rico)\\b.*") && !n.contains("no ")) return new Answer(4, false);
        if (n.matches(".*\\b(regular|mas o menos|normal)\\b.*")) return new Answer(3, false);
        if (n.matches(".*\\b(pesima|pesimo|terrible|horrible|muy mal|muy mala)\\b.*")) return new Answer(1, false);
        if (n.matches(".*\\b(mala|malo|mal)\\b.*")) return new Answer(2, false);
        return null;
    }

    record Answer(int rating, boolean noShow) {}

    private record PendingPoll(String jid, String question) {}
}

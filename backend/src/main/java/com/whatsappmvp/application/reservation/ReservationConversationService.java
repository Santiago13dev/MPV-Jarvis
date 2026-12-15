package com.whatsappmvp.application.reservation;

import com.whatsappmvp.application.reservation.AvailabilityModels.Reason;
import com.whatsappmvp.application.reservation.AvailabilityModels.RequestCheck;
import com.whatsappmvp.application.reservation.ReservationIntentExtractor.Context;
import com.whatsappmvp.application.reservation.ReservationIntentExtractor.Extraction;
import com.whatsappmvp.application.reservation.ReservationIntentExtractor.Intent;
import com.whatsappmvp.application.service.HumanTransferService;
import com.whatsappmvp.application.service.ReservationService;
import com.whatsappmvp.application.service.ReservationService.CreateCommand;
import com.whatsappmvp.application.service.ReservationService.ModifyCommand;
import com.whatsappmvp.application.service.ReservationService.Outcome;
import com.whatsappmvp.domain.enums.CelebrationType;
import com.whatsappmvp.domain.enums.ReservationStatus;
import com.whatsappmvp.domain.enums.ReservationType;
import com.whatsappmvp.domain.exception.BusinessException;
import com.whatsappmvp.infrastructure.persistence.entity.ConversationEntity;
import com.whatsappmvp.infrastructure.persistence.entity.ReservationDraftEntity;
import com.whatsappmvp.infrastructure.persistence.entity.ReservationDraftEntity.Mode;
import com.whatsappmvp.infrastructure.persistence.entity.ReservationEntity;
import com.whatsappmvp.infrastructure.persistence.entity.RestaurantSettingsEntity;
import com.whatsappmvp.infrastructure.persistence.jpa.ConversationJpaRepository;
import com.whatsappmvp.infrastructure.persistence.jpa.ReservationDraftJpaRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Motor conversacional de reservas por WhatsApp.
 *
 * Reparto de responsabilidades (nunca invertir):
 *   - El extractor (reglas + LLM) INTERPRETA el lenguaje del cliente → datos estructurados.
 *   - Este servicio lleva el estado (reservation_drafts en PostgreSQL) y decide qué preguntar.
 *   - ReservationAvailabilityService decide disponibilidad; ReservationService crea/modifica/cancela.
 *   - ReservationMessages redacta: toda cifra, fecha y alternativa sale del backend.
 *
 * El estado vive en BD (no en el historial del chat) y expira a los {@value #DRAFT_TTL_MINUTES} min de inactividad.
 * Una reserva solo se le confirma al cliente DESPUÉS de que ReservationService la guardó (hay número de reserva).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ReservationConversationService {

    public enum Kind {
        /** Respuesta lista para enviar. */
        REPLY,
        /** El cliente hizo otra pregunta: responder con FAQ/IA y añadir este recordatorio del borrador. */
        QUESTION_WITH_REMINDER,
        /** No es un tema de reservas: continuar con el motor híbrido existente. */
        NOT_HANDLED
    }

    public record Poll(String name, List<String> options, int selectableCount) {}

    public record Result(Kind kind, String text, Poll poll) {
        static Result reply(String t) { return new Result(Kind.REPLY, t, null); }
        static Result reply(String t, Poll p) { return new Result(Kind.REPLY, t, p); }
        static Result question(String reminder) { return new Result(Kind.QUESTION_WITH_REMINDER, reminder, null); }
        static Result notHandled() { return new Result(Kind.NOT_HANDLED, null, null); }
    }

    static final int DRAFT_TTL_MINUTES = 30;
    private static final int MAX_OFFERED = 6;
    private static final String HUMAN_OFFER_ACTION = "HUMAN_TRANSFER_OFFERED";

    // Qué le preguntó el bot al cliente en el último turno
    private static final String A_PARTY = "PARTY_SIZE";
    private static final String A_DATE = "DATE";
    private static final String A_TIME = "TIME";
    private static final String A_TIME_ANY = "TIME_ANY";
    private static final String A_NAME = "NAME";
    private static final String A_TYPE = "TYPE";
    private static final String A_CELEBRATION = "CELEBRATION";
    private static final String A_BIRTHDAY_GENDER = "BIRTHDAY_GENDER";
    private static final String A_HONOREES = "HONOREES";
    private static final String A_DECORATION = "DECORATION";
    private static final String A_CONFIRM = "CONFIRM";
    private static final String A_RESERVATION = "RESERVATION";
    private static final String A_CHANGES = "CHANGES";
    private static final String A_PERSON_TYPE = "PERSON_TYPE";

    private final ReservationDraftJpaRepository drafts;
    private final ReservationService reservationService;
    private final ReservationAvailabilityService availability;
    private final ReservationCalendarService calendar;
    private final RestaurantSettingsService settingsService;
    private final ReservationMessages msg;
    private final ReservationIntentExtractor extractor;
    private final ReceiptStorageService storage;
    private final ConversationJpaRepository conversationRepository;
    private final HumanTransferService humanTransferService;

    // ══════════════════════════════════════════════════════════════════════
    // API pública
    // ══════════════════════════════════════════════════════════════════════

    @Transactional
    public boolean hasActiveDraft(ConversationEntity conv) {
        return activeDraft(conv.getId()).isPresent();
    }

    /** Descarta el borrador de la conversación (p. ej. al transferirla a un asesor). */
    @Transactional
    public void discardDraft(ConversationEntity conv) {
        drafts.findByConversationId(conv.getId()).ifPresent(this::deleteDraft);
    }

    /** Procesa un mensaje de TEXTO del cliente. */
    @Transactional
    public Result handleText(ConversationEntity conv, String phone, String text, String waMessageId) {
        if (text == null || text.isBlank()) return Result.notHandled();
        RestaurantSettingsEntity s = settingsService.get();
        int pivot = s.getReservationStartTime().getHour();
        ReservationDraftEntity draft = activeDraft(conv.getId()).orElse(null);
        text = pollOptionText(draft, text);

        Context ctx = new Context(draft != null ? draft.getAwaiting() : null, pivot,
                draft != null && draft.getMode() == Mode.MODIFY, draft != null);
        Extraction x = extractor.extract(text, ctx);
        // El LLM solo entra cuando hay un borrador abierto y las reglas locales no entendieron nada.
        // En la encuesta de celebración no hace falta: un fallo del proveedor añadía ruido
        // ("estoy teniendo dificultades") justo cuando el cliente está respondiendo el motivo.
        boolean surveyStep = draft != null && (A_CELEBRATION.equals(draft.getAwaiting())
                || A_BIRTHDAY_GENDER.equals(draft.getAwaiting()) || A_HONOREES.equals(draft.getAwaiting())
                || A_DECORATION.equals(draft.getAwaiting()) || A_PERSON_TYPE.equals(draft.getAwaiting()));
        if (draft != null && x.isEmpty() && !surveyStep) {
            x = extractor.enrich(text, ctx, x);
        }
        log.info("[RESERVATION] turn customer={} intent={} awaiting={} draft={}",
                mask(phone), x.intent(), ctx.awaiting(), draft != null ? draft.getMode() : "none");

        try {
            // Restricciones del VIP: no mascotas ni personas con movilidad reducida.
            String normalized = TextNormalizer.normalize(text);
            boolean vipRestriction = containsAny(normalized, "mascota", "mascotas", "perro", "perra", "gato",
                    "movilidad reducida", "silla de ruedas", "discapacidad");
            boolean vipContext = (draft != null && draft.getReservationType() == ReservationType.VIP)
                    || x.type() == ReservationType.VIP;
            if (vipRestriction && vipContext) {
                if (draft == null) {
                    ReservationDraftEntity d = newDraft(conv, Mode.CREATE);
                    d.setReservationType(ReservationType.VIP);
                    // Conserva los datos que el cliente ya dio (personas, fecha, hora, nombre).
                    applyCreateFields(d, x, null, text);
                    applyCelebrationFields(d, text, null);
                    return ask(d, A_TYPE, msg.vipRestrictionOffer(),
                            poll("¿Quieres una reserva normal?", List.of("Sí, reserva normal", "No")));
                }
                return ask(draft, A_TYPE, msg.vipRestrictionOffer(),
                        poll("¿Quieres una reserva normal?", List.of("Sí, reserva normal", "No")));
            }

            // "llevar 2 más", "agregar 2 personas", "quitar 2": modificación incremental.
            // Sin esto caía a la IA, que contestaba "puedes agregar..." pero no cambiaba nada.
            if (draft == null) {
                Result increment = tryIncrement(conv, phone, text, x, s);
                if (increment != null) return increment;
            }
            return draft == null
                    ? start(conv, phone, text, x, waMessageId, s, pivot)
                    : proceed(draft, conv, phone, x, waMessageId, s, text);
        } catch (BusinessException e) {
            log.warn("[RESERVATION] business rule rejected customer={}: {}", mask(phone), e.getMessage());
            return Result.reply(e.getMessage());
        } catch (RuntimeException e) {
            log.error("[RESERVATION] unexpected failure customer={}: {}", mask(phone), e.getMessage(), e);
            return Result.reply(msg.systemError());
        }
    }

    /**
     * Procesa una imagen/PDF del cliente como posible comprobante de pago.
     * Vacío = no hay reserva pendiente de pago → el pipeline deriva el archivo a un asesor.
     */
    @Transactional
    public Optional<String> handleReceipt(ConversationEntity conv, String phone, byte[] data, String mimeType,
                                          String caption, String waMessageId) {
        List<ReservationEntity> candidates = reservationService.findUpcomingActiveByPhone(phone).stream()
                .filter(r -> r.getStatus() == ReservationStatus.PENDING
                        || r.getStatus() == ReservationStatus.PAYMENT_PENDING
                        || r.getStatus() == ReservationStatus.PAYMENT_RECEIPT_SENT)
                .toList();
        if (candidates.isEmpty()) return Optional.empty();

        ReservationEntity target = null;
        if (caption != null) {
            Long number = firstNumber(caption);
            if (number != null) {
                target = candidates.stream().filter(r -> number.equals(r.getReservationNumber())).findFirst().orElse(null);
            }
        }
        if (target == null) {
            // La que está esperando pago y vence primero; si no, la primera
            target = candidates.stream()
                    .filter(r -> r.getStatus() != ReservationStatus.PAYMENT_RECEIPT_SENT)
                    .min(Comparator.comparing(r -> r.getHoldExpiresAt() != null
                            ? r.getHoldExpiresAt() : calendar.nowDateTime().plusYears(1)))
                    .orElse(candidates.get(0));
        }
        try {
            var stored = storage.store(target.getId(), data, mimeType);
            ReservationEntity updated = reservationService.registerReceipt(target.getId(), stored.relativePath(),
                    stored.mimeType(), waMessageId, Actor.customer(phone));
            String reply = msg.receiptReceived(updated);
            if (candidates.size() > 1) {
                reply += "\n\n(La asocié a la reserva #" + updated.getReservationNumber()
                        + ". Si era para otra, avísame con el número.)";
            }
            return Optional.of(reply);
        } catch (BusinessException e) {
            log.warn("[RESERVATION] receipt rejected customer={}: {}", mask(phone), e.getMessage());
            return Optional.of(e.getMessage());
        } catch (RuntimeException e) {
            log.error("[RESERVATION] receipt failure customer={}: {}", mask(phone), e.getMessage(), e);
            return Optional.of("No pude registrar tu comprobante en este momento. Un asesor lo revisará pronto. 😊");
        }
    }

    // ══════════════════════════════════════════════════════════════════════
    // Sin borrador: según la intención
    // ══════════════════════════════════════════════════════════════════════

    private Result start(ConversationEntity conv, String phone, String text, Extraction x, String waId,
                         RestaurantSettingsEntity s, int pivot) {
        return switch (x.intent()) {
            case CREATE_RESERVATION, CHECK_AVAILABILITY ->
                    advanceCreate(newDraft(conv, Mode.CREATE), x, conv, phone, waId, s, text);
            case MODIFY_RESERVATION -> {
                // En modificaciones "del sábado... al domingo" se re-interpreta tomando el destino
                Extraction xm = extractor.extract(text, new Context(null, pivot, true));
                yield startManage(conv, phone, xm, s, true);
            }
            case CANCEL_RESERVATION -> startManage(conv, phone, x, s, false);
            case GET_RESERVATION -> showReservations(phone, x);
            case PAYMENT_RECEIPT -> {
                List<ReservationEntity> upcoming = reservationService.findUpcomingActiveByPhone(phone);
                Optional<ReservationEntity> pending = upcoming.stream()
                        .filter(r -> r.getStatus() == ReservationStatus.PENDING
                                || r.getStatus() == ReservationStatus.PAYMENT_PENDING)
                        .findFirst();
                if (pending.isPresent()) {
                    yield Result.reply(msg.askReceiptImage());
                }
                Optional<ReservationEntity> inReview = upcoming.stream()
                        .filter(r -> r.getStatus() == ReservationStatus.PAYMENT_RECEIPT_SENT)
                        .findFirst();
                if (inReview.isPresent()) {
                    yield Result.reply(msg.receiptInReview(inReview.get()));
                }
                Optional<ReservationEntity> confirmed = upcoming.stream()
                        .filter(r -> r.getStatus() == ReservationStatus.CONFIRMED)
                        .findFirst();
                if (confirmed.isPresent()) {
                    yield Result.reply(msg.alreadyConfirmed(confirmed.get()));
                }
                // Sin reserva pendiente ni confirmada: se contesta con lo que sí aplica
                // (nunca "quedó confirmada": eso sería mentirle al cliente).
                yield Result.reply(upcoming.isEmpty() ? msg.noReservations() : msg.noPendingPayment());
            }
            case GENERAL_QUESTION -> {
                // "¿tienen VIP?" / "¿cómo es el espacio privado?" no debe caer a la IA genérica:
                // se informa el VIP y se arranca el flujo de reserva con el tipo ya elegido.
                // Pero una pregunta de HORARIO ("¿hasta qué hora va el servicio VIP?") es horario,
                // no info del VIP: se deja pasar a la FAQ de horarios (sujeto a disponibilidad).
                if (x.type() == ReservationType.VIP && !isHoursQuestion(text)) {
                    ReservationDraftEntity d = newDraft(conv, Mode.CREATE);
                    d.setReservationType(ReservationType.VIP);
                    Result next = advanceCreate(d, x, conv, phone, waId, s, text);
                    yield Result.reply(msg.vipInfo() + "\n\n" + next.text());
                }
                yield Result.notHandled();
            }
            default -> Result.notHandled();
        };
    }

    // ══════════════════════════════════════════════════════════════════════
    // Con borrador
    // ══════════════════════════════════════════════════════════════════════

    private Result proceed(ReservationDraftEntity d, ConversationEntity conv, String phone, Extraction x,
                           String waId, RestaurantSettingsEntity s, String text) {
        // Cambio de tema: gestionar una reserva existente mientras se armaba una nueva
        if (d.getMode() == Mode.CREATE
                && (x.intent() == Intent.CANCEL_RESERVATION || x.intent() == Intent.MODIFY_RESERVATION)) {
            boolean modify = x.intent() == Intent.MODIFY_RESERVATION;
            List<ReservationEntity> existing = reservationService.findUpcomingActiveByPhone(phone);
            // "cambiar a 6 personas" mientras confirma su reserva nueva: es un cambio del borrador,
            // no de una reserva guardada. Sin reservas guardadas no hay nada más que gestionar.
            if (!(modify && existing.isEmpty())) {
                deleteDraft(d);
                if (existing.isEmpty()) {
                    return Result.reply(msg.draftDiscarded());
                }
                return startManage(conv, phone, x, s, modify);
            }
        }

        // Otra pregunta (o texto que nadie entendió): se responde y se conserva el borrador
        boolean awaitingSurvey = A_CELEBRATION.equals(d.getAwaiting())
                || A_BIRTHDAY_GENDER.equals(d.getAwaiting()) || A_HONOREES.equals(d.getAwaiting())
                || A_DECORATION.equals(d.getAwaiting()) || A_PERSON_TYPE.equals(d.getAwaiting());
        // "Más de 11" o "1 a 5 personas" son respuestas a la pregunta de personas que el extractor
        // no parsea como número: deben ir al motor, no al recordatorio/IA (que alucinaba VIP).
        boolean partyPollAnswer = isPartyPollAnswer(d, text);
        // "ninguno" tras ofrecerle los horarios por pedir una hora por fuera: va al motor (pasa al dueño)
        boolean offHoursAnswer = A_TIME.equals(d.getAwaiting()) && d.getOffHoursAttempts() != null
                && d.getOffHoursAttempts() >= 1 && TextNormalizer.normalize(text).contains("ninguno");
        // Un saludo en medio de la reserva ("hola", "buenas"): se saluda y se retoma, sin pasar por la IA
        if (isBareGreeting(text)) {
            return Result.reply("¡Hola! 👋 " + reminder(d));
        }
        // "Otro día" (opción de la encuesta) o "ninguno de esos días" mientras se pregunta el día:
        // las reservas son solo esos días, así que lo revisa el encargado directamente.
        if (A_DATE.equals(d.getAwaiting()) && !x.date().isResolved() && wantsAnotherDay(text)) {
            deleteDraft(d);
            return Result.reply(humanTransferService.transferToHuman(conv, "FECHA_ESPECIAL", text));
        }
        // "otra hora", "más tarde", "ninguna me sirve" mientras se pregunta la hora: se le pide la hora que
        // necesita. Si la que escribe está por fuera de los horarios, pasa directo al encargado.
        if ((A_TIME.equals(d.getAwaiting()) || A_TIME_ANY.equals(d.getAwaiting())) && !x.time().hasTime() && !x.time().hasPeriod()
                && wantsAnotherTime(text)) {
            int tries = d.getOffHoursAttempts() != null ? d.getOffHoursAttempts() : 0;
            if (tries >= 1) {
                return offHoursToOwner(d, conv, text);
            }
            d.setOffHoursAttempts(1);
            return ask(d, A_TIME, msg.askOtherTime());
        }
        if (x.isEmpty() && !awaitingSurvey && !partyPollAnswer && !offHoursAnswer) {
            return Result.question(reminder(d));
        }
        if (awaitingSurvey && text != null && text.contains("?")) {
            return Result.question(reminder(d));
        }

        // Pregunta que menciona datos ("¿abren el domingo?", "¿cuánto cuesta para 5 personas?"): es una consulta,
        // no una respuesta a lo que el bot preguntó. Se responde con FAQ/IA SIN tocar el borrador.
        boolean pureQuestion = !awaitingSurvey && x.intent() == Intent.GENERAL_QUESTION
                && !x.yes() && !x.no() && !x.discard()
                && x.ordinal() == 0 && x.reservationNumber() == null
                && !answersAwaited(d, x);
        if (pureQuestion) {
            return Result.question(reminder(d));
        }

        String awaitingBefore = d.getAwaiting();
        LocalTime timeBefore = d.getSlotTime();
        LocalDate dateBefore = d.getSlotDate();
        Integer partyBefore = d.getPartySize();

        Result result = switch (d.getMode()) {
            case CREATE -> advanceCreate(d, x, conv, phone, waId, s, text);
            case MODIFY -> continueModify(d, x, conv, phone, s);
            case CANCEL -> continueCancel(d, x, phone);
        };

        // El cliente corrigió un dato mientras el bot preguntaba otra cosa: se lo confirmamos.
        // Antes el cambio se aplicaba en silencio (pidió "mejor a la 1" y el resumen salía a la 1
        // sin que el bot lo hubiera dicho nunca).
        return withNote(changedNote(d, awaitingBefore, timeBefore, dateBefore, partyBefore), result);
    }

    /** Aviso del dato que el cliente cambió fuera de la pregunta que el bot le hizo. */
    private String changedNote(ReservationDraftEntity d, String prev, LocalTime timeBefore,
                               LocalDate dateBefore, Integer partyBefore) {
        if (d.getMode() != Mode.CREATE || prev == null) return null;
        if (d.getSlotTime() != null && !d.getSlotTime().equals(timeBefore)
                && !A_TIME.equals(prev) && !A_TIME_ANY.equals(prev)) {
            return "Listo, actualicé la hora a " + msg.time(d.getSlotTime()) + ".";
        }
        if (d.getSlotDate() != null && !d.getSlotDate().equals(dateBefore) && !A_DATE.equals(prev)) {
            return "Listo, actualicé la fecha al " + msg.date(d.getSlotDate()) + ".";
        }
        if (d.getPartySize() != null && !d.getPartySize().equals(partyBefore) && !A_PARTY.equals(prev)) {
            return "Listo, actualicé las personas a " + d.getPartySize() + ".";
        }
        return null;
    }

    // ══════════════════════════════════════════════════════════════════════
    // CREAR
    // ══════════════════════════════════════════════════════════════════════

    private Result advanceCreate(ReservationDraftEntity d, Extraction x, ConversationEntity conv, String phone,
                                 String waId, RestaurantSettingsEntity s, String text) {
        String prev = d.getAwaiting();

        // Encuestas con opción "Más de N" o rangos "1 a 5": se pide el número exacto por texto.
        String nText = TextNormalizer.normalize(text);
        if (A_PARTY.equals(prev) && (nText.contains("mas de") || nText.matches("\\d+\\s*a\\s*\\d+\\s*personas?"))) {
            d.setPartySize(null);
            return ask(d, A_PARTY, "¿Cuántas personas exactamente? Escribe solo el número.");
        }
        if (A_HONOREES.equals(prev) && nText.contains("mas de")) {
            d.setHonorees(null);
            return ask(d, A_HONOREES, "¿Cuántos homenajeados exactamente? Escribe solo el número.");
        }

        // Persona natural o miembro de la Policía Nacional (se pregunta al empezar el flujo).
        if (A_PERSON_TYPE.equals(prev)) {
            if (nText.contains("policia") || nText.contains("nacional") || nText.contains("miembro")) {
                d.setPersonType("POLICIA");
                deleteDraft(d);
                return Result.reply(humanTransferService.transferToHuman(conv, "MIEMBRO_POLICIA", text));
            }
            if (nText.contains("natural") || nText.contains("personal")) {
                d.setPersonType("NATURAL");
            } else {
                return ask(d, A_PERSON_TYPE, msg.askPersonType(),
                        poll("¿Eres persona natural o miembro de la Policía Nacional?",
                                List.of("Persona natural", "Miembro de la Policía Nacional")));
            }
        }

        // Respuestas cortas según lo último que se preguntó
        if (A_TYPE.equals(prev) && x.yes() && d.getReservationType() == ReservationType.VIP) {
            d.setReservationType(ReservationType.NORMAL);
        }
        if (A_TYPE.equals(prev) && d.getReservationType() == null) {
            if (nText.contains("vip") || nText.contains("privado")) {
                d.setReservationType(ReservationType.VIP);
            } else if (nText.contains("normal")) {
                d.setReservationType(ReservationType.NORMAL);
            }
        }
        if (A_PARTY.equals(prev) && d.getReservationType() == ReservationType.VIP && nText.contains("normal")) {
            d.setReservationType(ReservationType.NORMAL);
        }
        boolean changed = applyCreateFields(d, x, prev, text);
        changed |= applyCelebrationFields(d, text, prev);

        // Encuesta de celebración: se da una segunda oportunidad y luego se cierra sola.
        // Antes, cualquier mensaje que no fuera un motivo (un "hola", una corrección de hora)
        // devolvía la misma pregunta para siempre y el cliente quedaba atrapado.
        String pre = null;
        if (A_CELEBRATION.equals(prev) && d.getCelebrationType() == null) {
            int attempts = d.getSurveyAttempts() == null ? 0 : d.getSurveyAttempts();
            if (attempts + 1 >= 2) {
                d.setCelebrationType(CelebrationType.NONE);
                d.setHonorees(0);
                d.setSurveyAttempts(0);
                pre = msg.surveySkipped();
            } else {
                d.setSurveyAttempts(attempts + 1);
                return ask(d, A_CELEBRATION, msg.askCelebrationRetry());
            }
        } else if (d.getCelebrationType() != null && d.getSurveyAttempts() != null
                && d.getSurveyAttempts() > 0) {
            d.setSurveyAttempts(0);
        }
        if (A_TIME.equals(prev) && !x.time().hasTime()) {
            LocalTime picked = pickOffered(d, x);
            // Fallback: el cliente respondió "1", "2"... a la lista numerada (cuando la encuesta no se pudo leer)
            if (picked == null) picked = pickOfferedByNumber(d, text);
            if (picked != null) {
                d.setSlotTime(picked);
                d.setOfferedTimes(null);
                changed = true;
            }
        }

        // Abandonar / negar. "no" respondiendo a la encuesta de celebración significa "ninguna".
        boolean surveyAnswer = A_CELEBRATION.equals(prev) || A_BIRTHDAY_GENDER.equals(prev)
                || A_HONOREES.equals(prev) || A_DECORATION.equals(prev) || A_PERSON_TYPE.equals(prev);
        if (x.discard() || (x.no() && !surveyAnswer && !A_TIME.equals(prev)
                && !A_TIME_ANY.equals(prev) && !A_DATE.equals(prev))) {
            return discardCreate(d);
        }
        // Ya le ofrecimos los horarios tras pedir una hora por fuera y dice que ninguno le sirve
        if (A_TIME.equals(prev) && d.getOffHoursAttempts() != null && d.getOffHoursAttempts() >= 1
                && (x.no() || TextNormalizer.normalize(text).contains("ninguno"))) {
            return offHoursToOwner(d, conv, text);
        }
        if (x.no() && !surveyAnswer) {
            return ask(d, prev, "Entendido. Dime qué día u horario te funciona mejor, "
                    + "o escribe *cancelar* si prefieres dejarlo así.");
        }

        // Decoración y postre: "no" = solo guardar el espacio (sin decoración ni postre).
        if (A_DECORATION.equals(prev) && x.no()) {
            d.setCelebrationType(CelebrationType.NONE);
            d.setHonorees(0);
        }

        if (x.date().status() == DateExpressionResolver.Status.AMBIGUOUS) {
            ReservationType t = d.getReservationType() != null ? d.getReservationType() : ReservationType.NORMAL;
            return ask(d, A_DATE, msg.askDateAmbiguous(x.date().note(), t));
        }

        // Personas inválidas o grupo demasiado grande: se resuelve ANTES de seguir preguntando
        // ("reserva para 0" / "para 50" no deben llegar hasta que se pide la fecha).
        if (d.getPartySize() != null && d.getPartySize() < 1) {
            d.setPartySize(null);
            return ask(d, A_PARTY, msg.partyInvalid());
        }
        int maxParty = s.getMaxPartySize() != null ? s.getMaxPartySize() : 0;
        if (maxParty > 0 && d.getPartySize() != null && d.getPartySize() > maxParty) {
            return handToHuman(d, conv, msg.partyTooLarge(maxParty), "GRUPO_GRANDE");
        }

        // Primera pregunta de toda reserva: ¿persona natural o miembro de la Policía Nacional?
        if (d.getPersonType() == null) {
            return ask(d, A_PERSON_TYPE, msg.askPersonType(),
                    poll("¿Eres persona natural o miembro de la Policía Nacional?",
                            List.of("Persona natural", "Miembro de la Policía Nacional")));
        }

        // Segunda pregunta: tipo (normal o VIP). Define los días, el cupo y el precio.
        if (d.getReservationType() == null) {
            return ask(d, A_TYPE, msg.askReservationType(),
                    poll("¿Qué tipo de reserva quieres?", List.of("Reserva normal", "VIP privado")));
        }
        int vipCap = s.getVipCapacity() != null ? s.getVipCapacity() : 15;
        if (d.getReservationType() == ReservationType.VIP && d.getPartySize() != null && d.getPartySize() > vipCap) {
            return ask(d, A_PARTY, msg.vipPartyTooLarge(vipCap), poll("¿Para cuántas personas?", vipPartyOptions(vipCap)));
        }

        // ¿Qué falta? Solo se pregunta lo que no se sabe
        ReservationType type = d.getReservationType();
        if (d.getPartySize() == null) {
            List<String> opts = type == ReservationType.VIP
                    ? vipPartyOptions(s.getVipCapacity() != null ? s.getVipCapacity() : 15)
                    : partyOptions();
            return ask(d, A_PARTY, msg.askPartySize(type), poll("¿Para cuántas personas?", opts));
        }
        if (d.getSlotDate() == null) {
            List<String> dates = new java.util.ArrayList<>(dateOptions(type));
            // Última opción: otro día → el encargado revisa si es posible
            dates.add(ReservationMessages.OTHER_DAY_OPTION);
            return ask(d, A_DATE, msg.askDate(d.getPartySize(), type), poll("¿Para qué día?", dates));
        }

        // Problemas a nivel de día / grupo (día cerrado, bloqueado, grupo demasiado grande...)
        Result dayIssue = dayProblem(d, conv, type, s);
        if (dayIssue != null) return dayIssue;

        // Sin hora → ofrecer franjas reales
        if (d.getSlotTime() == null) {
            TimeExpressionResolver.Period period = x.time().hasPeriod() ? x.time().period() : null;
            return offerSlots(d, type, s, period);
        }

        // Verificación definitiva contra el backend (incluye celebración y homenajeados)
        RequestCheck c = availability.check(d.getSlotDate(), d.getSlotTime(), type, d.getPartySize(), null,
                d.getCelebrationType(), d.getHonorees());
        if (!c.available()) {
            LocalTime asked = d.getSlotTime();
            d.setSlotTime(null);
            // Hora por fuera del horario de reservas (ej. 6 PM): se ofrecen los horarios y, si insiste
            // con una hora por fuera, lo atiende el dueño para revisar si es posible.
            if (c.reason() == Reason.INVALID_SLOT && asked != null) {
                int tries = d.getOffHoursAttempts() != null ? d.getOffHoursAttempts() : 0;
                if (tries >= 1) {
                    return offHoursToOwner(d, conv, text);
                }
                d.setOffHoursAttempts(tries + 1);
                d.setOfferedTimes(c.alternatives().isEmpty() ? null : csv(c.alternatives()));
                return ask(d, A_TIME, msg.offHours(asked));
            }
            if (c.alternatives().isEmpty()) {
                d.setSlotDate(null);
                d.setOfferedTimes(null);
                return ask(d, A_DATE, msg.reasonText(c));
            }
            d.setOfferedTimes(csv(c.alternatives()));
            return ask(d, A_TIME, msg.reasonText(c));
        }

        // Encuesta de celebración (motivo, decoración y homenajeados) antes de pedir el nombre.
        if (d.getCelebrationType() == null) {
            return ask(d, A_CELEBRATION, msg.askCelebration(),
                    poll("¿Cuál es el motivo?", celebrationOptions()));
        }
        if (d.getCelebrationType() == CelebrationType.BIRTHDAY) {
            return ask(d, A_BIRTHDAY_GENDER, msg.askBirthdayGender(),
                    poll("¿El cumpleaños es de...?", List.of("Hombre", "Mujer")));
        }
        if (d.getCelebrationType().isCelebration() && d.getHonorees() == null) {
            // Primero se confirma la decoración y postre (opcional, +$40.000) y luego los homenajeados.
            if (A_DECORATION.equals(prev)) {
                return ask(d, A_HONOREES, msg.askHonorees(),
                        poll("¿Cuántos homenajeados?", honoreeOptions()));
            }
            return ask(d, A_DECORATION, msg.askDecoration(),
                    poll("¿Quieres decoración y postre?", List.of("Sí", "No")));
        }
        if (d.getCelebrationType() == CelebrationType.NONE && d.getHonorees() == null) {
            d.setHonorees(0);
        }

        if (d.getCustomerName() == null || d.getCustomerName().isBlank()) {
            return withNote(pre, ask(d, A_NAME, msg.askName()));
        }

        boolean confirm = A_CONFIRM.equals(prev) && x.yes() && !changed;
        if (confirm) {
            return createReservation(d, conv, phone, waId, type);
        }
        d.setOfferedTimes(null);
        return withNote(pre, ask(d, A_CONFIRM,
                msg.confirmPrompt(type, d.getSlotDate(), d.getSlotTime(), d.getPartySize(), c.price(),
                        d.getCustomerName(), d.getCelebrationType(), d.getHonorees()),
                poll("¿Confirmas la reserva?", List.of("Sí", "No"))));
    }

    /** Antepone un aviso al texto de la respuesta conservando la encuesta (poll). */
    private Result withNote(String note, Result r) {
        if (note == null || note.isBlank() || r.text() == null) return r;
        return new Result(r.kind(), note + "\n\n" + r.text(), r.poll());
    }

    /** Interpreta el motivo de celebración y los homenajeados desde el texto libre. */
    private boolean applyCelebrationFields(ReservationDraftEntity d, String text, String prev) {
        boolean changed = false;
        String n = TextNormalizer.normalize(text);

        CelebrationType parsed = parseCelebration(n);
        if (parsed != null) {
            // "solo guardar el espacio" es explícito y vale desde el primer mensaje.
            // "no"/"ninguna" solo significa NONE cuando el bot acaba de preguntar el motivo.
            boolean explicitNone = parsed == CelebrationType.NONE
                    && containsAny(n, "solo guardar", "solo apartar", "sin celebracion", "sin celebración",
                    "solo la mesa", "solo reserva");
            if (explicitNone || parsed != CelebrationType.NONE
                    || A_CELEBRATION.equals(prev) || A_BIRTHDAY_GENDER.equals(prev)) {
                if (d.getCelebrationType() != parsed) {
                    d.setCelebrationType(parsed);
                    changed = true;
                }
            }
        } else if (A_CELEBRATION.equals(prev) && isNo(n)) {
            d.setCelebrationType(CelebrationType.NONE);
            d.setHonorees(0);
            changed = true;
        }

        // Cumpleaños sin género: si en el mismo mensaje dice hombre/mujer, se afina.
        if (d.getCelebrationType() == CelebrationType.BIRTHDAY) {
            if (containsAny(n, "hombre", "masculino", "nino", "niño", "varon", "varón")) {
                d.setCelebrationType(CelebrationType.BIRTHDAY_MALE);
                changed = true;
            } else if (containsAny(n, "mujer", "femenino", "nina", "niña")) {
                d.setCelebrationType(CelebrationType.BIRTHDAY_FEMALE);
                changed = true;
            }
        }

        if (A_HONOREES.equals(prev) || (d.getCelebrationType() != null
                && d.getCelebrationType().isCelebration() && containsAny(n, "homenajeado", "homenajeados"))) {
            Integer honorees = parseHonorees(n);
            if (honorees != null && !honorees.equals(d.getHonorees())) {
                d.setHonorees(honorees);
                changed = true;
            }
        }
        return changed;
    }

    private CelebrationType parseCelebration(String n) {
        if (containsAny(n, "primera comunion", "primera comunión", "comunion", "comunión")) {
            return CelebrationType.FIRST_COMMUNION;
        }
        if (containsAny(n, "aniversario", "aniversarios")) return CelebrationType.ANNIVERSARY;
        if (containsAny(n, "grado", "grados", "graduacion", "graduación")) return CelebrationType.GRADUATION;
        if (containsAny(n, "cumple", "cumpleanos", "cumpleaños", "birthday")) {
            if (containsAny(n, "hombre", "masculino", "nino", "niño", "varon", "varón")) {
                return CelebrationType.BIRTHDAY_MALE;
            }
            if (containsAny(n, "mujer", "femenino", "nina", "niña")) {
                return CelebrationType.BIRTHDAY_FEMALE;
            }
            return CelebrationType.BIRTHDAY;
        }
        if (containsAny(n, "solo guardar", "solo apartar", "sin celebracion", "sin celebración",
                "ninguna", "ninguno", "no gracias", "solo la mesa", "solo reserva")) {
            return CelebrationType.NONE;
        }
        return null;
    }

    private Integer parseHonorees(String n) {
        if (containsAny(n, "solo uno", "solo una", "un homenajeado", "una homenajeada", "1 homenajeado")) {
            return 1;
        }
        Matcher m = Pattern.compile("(\\d{1,2})").matcher(n);
        if (m.find()) {
            try {
                int v = Integer.parseInt(m.group(1));
                if (v >= 1 && v <= 100) return v;
            } catch (NumberFormatException ignored) {
                // sigue
            }
        }
        if (containsAny(n, "dos")) return 2;
        if (containsAny(n, "tres")) return 3;
        if (containsAny(n, "cuatro")) return 4;
        if (containsAny(n, "cinco")) return 5;
        return null;
    }

    private boolean containsAny(String n, String... words) {
        for (String w : words) if (n.contains(w)) return true;
        return false;
    }

    /** "Más de 11" o "1 a 5 personas": respuesta a la pregunta de personas que el extractor no
     *  parsea como número. Debe ir al motor de reservas, no al recordatorio/IA. */
    private boolean isPartyPollAnswer(ReservationDraftEntity d, String text) {
        if (d == null || !A_PARTY.equals(d.getAwaiting()) || text == null) return false;
        String n = TextNormalizer.normalize(text);
        return n.contains("mas de") || n.matches("\\d+\\s*a\\s*\\d+\\s*personas?");
    }

    /** ¿La pregunta es de horario (hasta qué hora / horario / cierran)? Entonces no es info del VIP. */
    private boolean isHoursQuestion(String text) {
        if (text == null) return false;
        String n = TextNormalizer.normalize(text);
        return n.contains("hora") || n.contains("horario") || n.contains("cierran")
                || n.contains("abren") || n.contains("atienden") || n.contains("hasta que")
                || n.contains("hasta cuando");
    }

    private boolean isNo(String n) {
        return n.matches(".*\\b(no|nop|nel|ninguna|ninguno)\\b.*");
    }

    private boolean applyCreateFields(ReservationDraftEntity d, Extraction x, String prev, String text) {
        boolean changed = false;
        if (x.type() != null && x.type() != d.getReservationType()) {
            d.setReservationType(x.type());
            changed = true;
        }
        // "1 homenajeado" o "2 personas" respondiendo a la encuesta de celebración NO son el tamaño del grupo.
        boolean surveyAnswer = A_CELEBRATION.equals(prev) || A_BIRTHDAY_GENDER.equals(prev)
                || A_HONOREES.equals(prev) || A_DECORATION.equals(prev) || A_PERSON_TYPE.equals(prev);
        // "3 homenajeados" es cantidad de homenajeados, NO de personas: su número no debe pisar
        // el tamaño de grupo ya confirmado (antes "3 homenajeados" dejaba el grupo en 3 personas).
        boolean mentionsHonorees = text != null
                && TextNormalizer.normalize(text).contains("homenajeado");
        if (!surveyAnswer && !mentionsHonorees && x.partySize() != null
                && !x.partySize().equals(d.getPartySize())) {
            d.setPartySize(x.partySize());
            changed = true;
        }
        if (x.customerName() != null && !x.customerName().equals(d.getCustomerName())) {
            d.setCustomerName(x.customerName());
            changed = true;
        }
        if (x.receiptPhone() != null && !x.receiptPhone().equals(d.getReceiptPhone())) {
            d.setReceiptPhone(x.receiptPhone());
            changed = true;
        }
        if (x.date().isResolved() && !x.date().date().equals(d.getSlotDate())) {
            d.setSlotDate(x.date().date());
            d.setOfferedTimes(null);
            changed = true;
        }
        if (x.time().hasTime() && !x.time().time().equals(d.getSlotTime())) {
            d.setSlotTime(x.time().time());
            changed = true;
        }
        if (x.customerName() != null && !x.customerName().equals(d.getCustomerName())) {
            d.setCustomerName(x.customerName());
            changed = true;
        }
        return changed;
    }

    /** null = el día y el grupo son válidos; si no, deja el borrador listo para la siguiente respuesta. */
    private Result dayProblem(ReservationDraftEntity d, ConversationEntity conv, ReservationType type,
                              RestaurantSettingsEntity s) {
        LocalDate date = d.getSlotDate();
        RequestCheck c = availability.check(date, s.getReservationStartTime(), type, d.getPartySize(), null,
                d.getCelebrationType(), d.getHonorees());
        Reason reason = c.reason();
        if (c.available()) return null;

        if (reason == Reason.PAST_DATE || reason == Reason.CLOSED_DAY) {
            d.setSlotDate(null);
            d.setSlotTime(null);
            d.setOfferedTimes(null);
            return ask(d, A_DATE, msg.reasonText(c));
        }
        if (reason == Reason.BLOCKED && calendar.isDateBlocked(date)) {
            List<LocalDate> next = calendar.nextBookableDays(date.plusDays(1), 2, s, type);
            d.setSlotDate(null);
            d.setSlotTime(null);
            d.setOfferedTimes(null);
            String text = "Para el " + msg.date(date) + " no estamos recibiendo reservas."
                    + (next.isEmpty() ? "" : " Puedo revisar el "
                    + orJoin(next.stream().map(msg::date).toList()) + ". ¿Te sirve?");
            return ask(d, A_DATE, text);
        }
        if (reason == Reason.INVALID_PARTY_SIZE) {
            d.setPartySize(null);
            return ask(d, A_PARTY, msg.reasonText(c));
        }
        if (reason == Reason.PARTY_TOO_LARGE) {
            return handToHuman(d, conv, msg.reasonText(c), "GRUPO_GRANDE");
        }
        if (reason == Reason.VIP_TAKEN) {
            return handToHuman(d, conv, msg.vipTakenForDay(date), "VIP_OCUPADO");
        }
        if (reason == Reason.VIP_CAPACITY_EXCEEDED) {
            return ask(d, A_TYPE, msg.reasonText(c),
                    poll("¿Prefieres una reserva normal?", List.of("Sí, reserva normal", "No")));
        }
        return null; // problemas de franja: se resuelven con la hora
    }

    private Result offerSlots(ReservationDraftEntity d, ReservationType type, RestaurantSettingsEntity s,
                              TimeExpressionResolver.Period period) {
        LocalDate date = d.getSlotDate();
        int party = d.getPartySize();
        List<LocalTime> all = availability.findAvailableSlots(date, type, party, null);
        if (all.isEmpty()) {
            List<LocalDate> next = calendar.nextBookableDays(date.plusDays(1), 2, s, type);
            d.setSlotDate(null);
            d.setOfferedTimes(null);
            return ask(d, A_DATE, msg.noSlotsThatDay(date, next));
        }
        List<LocalTime> slots = filterPeriod(all, period);
        if (slots.isEmpty()) {
            d.setOfferedTimes(csv(limit(all)));
            return ask(d, A_TIME_ANY, msg.noSlotsInPeriod(date));
        }
        List<LocalTime> shown = limit(slots);
        d.setOfferedTimes(csv(shown));
        List<String> options = new java.util.ArrayList<>(shown.stream().map(msg::time).toList());
        String text = msg.offerSlots(date, party, type, shown);
        // Última opción: otra hora → el encargado revisa si es posible
        options.add(ReservationMessages.OTHER_TIME_OPTION);
        return ask(d, A_TIME, text, poll("¿A qué hora?", options));
    }

    private Result createReservation(ReservationDraftEntity d, ConversationEntity conv, String phone,
                                     String waId, ReservationType type) {
        String key = waId != null && !waId.isBlank() ? "wa:" + waId : "draft:" + d.getId() + ":" + d.getUpdatedAt();
        Outcome o = reservationService.create(new CreateCommand(
                d.getCustomerName(), phone, d.getReceiptPhone(), type, d.getSlotDate(), d.getSlotTime(),
                d.getPartySize(), null, conv.getId(), key, d.getCelebrationType(), d.getHonorees(),
                null, Actor.customer(phone)));

        if (o.ok() || o.duplicate()) {
            deleteDraft(d);
            // Pregunta final: ¿se entendió todo o necesita un asesor? Si dice que sí, se transfiere
            // (lo ejecuta el paso HUMAN_TRANSFER_OFFERED del pipeline).
            conv.setPendingAction(HUMAN_OFFER_ACTION);
            conv.setPendingActionData("{\"offer\":true}");
            conversationRepository.save(conv);
            return Result.reply(msg.created(o.reservation()) + "\n\n" + msg.askAllClear(),
                    poll("¿Necesitas ayuda de un asesor?", List.of("Sí, necesito ayuda", "No, todo claro")));
        }
        // El cupo se ocupó entre el resumen y la confirmación: se vuelve a ofrecer lo real
        RequestCheck c = o.check();
        if (c.reason() == Reason.VIP_TAKEN) {
            return handToHuman(d, conv, msg.vipTakenForDay(c.date()));
        }
        d.setSlotTime(null);
        if (c.alternatives().isEmpty()) {
            d.setSlotDate(null);
            d.setOfferedTimes(null);
            return ask(d, A_DATE, msg.reasonText(c));
        }
        d.setOfferedTimes(csv(c.alternatives()));
        return ask(d, A_TIME, msg.reasonText(c));
    }

    private Result discardCreate(ReservationDraftEntity d) {
        deleteDraft(d);
        return Result.reply(msg.draftDiscarded());
    }

    /** Horario especial: lo atiende el dueño directamente (el aviso le llega por WhatsApp con el contexto). */
    private Result offHoursToOwner(ReservationDraftEntity d, ConversationEntity conv, String text) {
        deleteDraft(d);
        return Result.reply(humanTransferService.transferToHuman(conv, "HORARIO_ESPECIAL", text));
    }

    /** Pasa la conversación al flujo existente de transferencia a asesor (paso HUMAN_TRANSFER_OFFERED). */
    private Result handToHuman(ReservationDraftEntity d, ConversationEntity conv, String text) {
        return handToHuman(d, conv, text, null);
    }

    /**
     * @param reason código que verá el dueño en el aviso si el cliente acepta (GRUPO_GRANDE, VIP_OCUPADO,
     *               HORARIO_ESPECIAL…). Se guarda en pending_action_data y lo lee el pipeline al aceptar.
     */
    private Result handToHuman(ReservationDraftEntity d, ConversationEntity conv, String text, String reason) {
        deleteDraft(d);
        conv.setPendingAction(HUMAN_OFFER_ACTION);
        conv.setPendingActionData(reason == null ? "{\"offer\":true}"
                : "{\"offer\":true,\"reason\":\"" + reason + "\"}");
        conversationRepository.save(conv);
        return Result.reply(text);
    }

    // ══════════════════════════════════════════════════════════════════════
    // MODIFICAR / CANCELAR
    // ══════════════════════════════════════════════════════════════════════

    // "llevar/agregar/sumar 2 (personas) (más|adicionales)", "somos 2 más", "2 más", "quitar 2"
    private static final Pattern INCREMENT = Pattern.compile(
            "(?:llevar|agregar|sumar|a[ñn]adir)\\s+(\\d{1,2})(?:\\s+personas?)?(?:\\s+(?:m[áa]s|adicional(?:es)?))?"
                    + "|(?:somos|vamos|ser[ií]amos)\\s+(\\d{1,2})\\s+personas?\\s+(?:m[áa]s|adicional(?:es)?)"
                    + "|(\\d{1,2})(?:\\s+personas?)?\\s+(?:m[áa]s|adicional(?:es)?)"
                    + "|(?:quitar|restar|eliminar|menos)\\s+(\\d{1,2})");

    /**
     * Modificación incremental de personas sobre una reserva activa. Devuelve null si el mensaje
     * no es un incremento o si no hay reserva activa (en ese caso sigue el pipeline normal).
     */
    private Result tryIncrement(ConversationEntity conv, String phone, String text, Extraction x,
                                RestaurantSettingsEntity s) {
        String n = TextNormalizer.normalize(text);
        // Una reserva nueva o una cancelación nunca son incrementos.
        if (n.contains("reservar") || n.contains("nueva reserva") || n.contains("cancel")) return null;
        Matcher m = INCREMENT.matcher(n);
        if (!m.find()) return null;
        List<ReservationEntity> list = reservationService.findUpcomingActiveByPhone(phone);
        if (list.isEmpty()) return null;

        int delta;
        if (m.group(1) != null) delta = Integer.parseInt(m.group(1));
        else if (m.group(2) != null) delta = Integer.parseInt(m.group(2));
        else if (m.group(3) != null) delta = Integer.parseInt(m.group(3));
        else delta = -Integer.parseInt(m.group(4));
        if (delta == 0) return null;

        ReservationEntity target = pickReservation(list, x);
        if (target == null) {
            return Result.reply("Tienes varias reservas activas. Dime el número (#) de la que quieres "
                    + "modificar y cuántas personas agregar. 😊");
        }
        int current = target.getPartySize() != null ? target.getPartySize() : 1;
        int next = current + delta;
        if (next < 1) return Result.reply(msg.partyInvalid());
        int maxParty = s.getMaxPartySize() != null ? s.getMaxPartySize() : 0;
        if (maxParty > 0 && next > maxParty) return Result.reply(msg.partyTooLarge(maxParty));

        ReservationDraftEntity d = newDraft(conv, Mode.MODIFY);
        d.setTargetReservationId(target.getId());
        d.setPartySize(next);
        return evaluateModify(d, conv, target);
    }

    private Result startManage(ConversationEntity conv, String phone, Extraction x, RestaurantSettingsEntity s,
                               boolean modify) {
        List<ReservationEntity> list = reservationService.findUpcomingActiveByPhone(phone);
        if (list.isEmpty()) return Result.reply(msg.noReservations());

        ReservationEntity target = pickReservation(list, x);
        ReservationDraftEntity d = newDraft(conv, modify ? Mode.MODIFY : Mode.CANCEL);
        if (target == null) {
            return ask(d, A_RESERVATION, msg.whichReservation(list, modify ? "modificar" : "cancelar"));
        }
        d.setTargetReservationId(target.getId());
        if (!modify) {
            return ask(d, A_CONFIRM, msg.cancelPrompt(target));
        }
        applyModifyFields(d, x);
        return evaluateModify(d, conv, target);
    }

    private Result continueModify(ReservationDraftEntity d, Extraction x, ConversationEntity conv,
                                  String phone, RestaurantSettingsEntity s) {
        String prev = d.getAwaiting();
        if (x.discard() || (x.no() && A_CONFIRM.equals(prev))) return discardManage(d);

        if (d.getTargetReservationId() == null) {
            List<ReservationEntity> list = reservationService.findUpcomingActiveByPhone(phone);
            if (list.isEmpty()) {
                deleteDraft(d);
                return Result.reply(msg.noReservations());
            }
            ReservationEntity t = pickReservation(list, x);
            if (t == null) return ask(d, A_RESERVATION, msg.whichReservation(list, "modificar"));
            d.setTargetReservationId(t.getId());
            applyModifyFields(d, x);
            return evaluateModify(d, conv, t);
        }

        ReservationEntity target = reservationService.getById(d.getTargetReservationId());
        if (!phone.equals(target.getPhoneNumber()) || !target.getStatus().isActive()) {
            deleteDraft(d);
            return Result.reply("Esa reserva ya no está activa, así que no puedo modificarla. "
                    + "Si quieres, hacemos una nueva 😊");
        }

        LocalTime picked = A_CHANGES.equals(prev) ? pickOffered(d, x) : null;
        boolean changed = applyModifyFields(d, x);
        if (picked != null) {
            d.setSlotTime(picked);
            d.setOfferedTimes(null);
            changed = true;
        }
        if (A_CONFIRM.equals(prev) && x.yes() && !changed) {
            return executeModify(d, conv, phone);
        }
        return evaluateModify(d, conv, target);
    }

    /** En MODIFY los campos del borrador son los NUEVOS valores (null = sin cambio). */
    private boolean applyModifyFields(ReservationDraftEntity d, Extraction x) {
        boolean changed = false;
        if (x.type() != null && x.type() != d.getReservationType()) {
            d.setReservationType(x.type());
            changed = true;
        }
        if (x.partySize() != null && !x.partySize().equals(d.getPartySize())) {
            d.setPartySize(x.partySize());
            changed = true;
        }
        if (x.date().isResolved() && !x.date().date().equals(d.getSlotDate())) {
            d.setSlotDate(x.date().date());
            d.setOfferedTimes(null);
            changed = true;
        }
        if (x.time().hasTime() && !x.time().time().equals(d.getSlotTime())) {
            d.setSlotTime(x.time().time());
            changed = true;
        }
        if (x.customerName() != null && !x.customerName().equals(d.getCustomerName())) {
            d.setCustomerName(x.customerName());
            changed = true;
        }
        return changed;
    }

    private Result evaluateModify(ReservationDraftEntity d, ConversationEntity conv, ReservationEntity target) {
        boolean anyChange = d.getSlotDate() != null || d.getSlotTime() != null
                || d.getPartySize() != null || d.getReservationType() != null
                || d.getCustomerName() != null;
        if (!anyChange) return ask(d, A_CHANGES, msg.askWhatToChange(target));

        LocalDate nd = d.getSlotDate() != null ? d.getSlotDate() : target.getSlotDate();
        LocalTime nt = d.getSlotTime() != null ? d.getSlotTime() : target.getSlotTime();
        int np = d.getPartySize() != null ? d.getPartySize()
                : (target.getPartySize() != null ? target.getPartySize() : 1);
        ReservationType ntype = d.getReservationType() != null ? d.getReservationType() : target.getReservationType();
        String nname = d.getCustomerName() != null ? d.getCustomerName() : target.getCustomerName();

        boolean same = nd.equals(target.getSlotDate()) && nt.equals(target.getSlotTime())
                && ntype == target.getReservationType()
                && np == (target.getPartySize() != null ? target.getPartySize() : 1)
                && Objects.equals(nname, target.getCustomerName());
        if (same) {
            d.setSlotDate(null);
            d.setSlotTime(null);
            d.setPartySize(null);
            d.setReservationType(null);
            d.setCustomerName(null);
            return ask(d, A_CHANGES, "Eso ya es lo que tiene tu reserva. " + msg.askWhatToChange(target));
        }

        // La propia reserva se excluye: sus cupos actuales cuentan como libres para el cambio
        RequestCheck c = availability.check(nd, nt, ntype, np, target.getId(),
                target.getCelebrationType(), target.getHonorees());
        if (!c.available()) {
            if (c.reason() == Reason.VIP_TAKEN) {
                return handToHuman(d, conv, msg.vipTakenForDay(nd), "VIP_OCUPADO");
            }
            boolean dateLevel = c.reason() == Reason.CLOSED_DAY || c.reason() == Reason.PAST_DATE
                    || (c.reason() == Reason.BLOCKED && calendar.isDateBlocked(nd));
            if (dateLevel) d.setSlotDate(null);
            d.setSlotTime(null);
            d.setOfferedTimes(csv(c.alternatives()));
            return ask(d, A_CHANGES, msg.reasonText(c));
        }
        d.setOfferedTimes(null);
        return ask(d, A_CONFIRM, msg.modifyPrompt(target, nd, nt, np, ntype, nname, c.price(),
                target.getCelebrationType(), target.getHonorees()));
    }

    private Result executeModify(ReservationDraftEntity d, ConversationEntity conv, String phone) {
        Outcome o = reservationService.modify(d.getTargetReservationId(), new ModifyCommand(
                d.getSlotDate(), d.getSlotTime(), d.getPartySize(), d.getReservationType(),
                d.getCustomerName(), null, null, null, phone, Actor.customer(phone)));
        if (o.unchanged()) {
            deleteDraft(d);
            return Result.reply("Tu reserva ya estaba con esos datos, no hice cambios.");
        }
        if (!o.ok()) {
            RequestCheck c = o.check();
            if (c.reason() == Reason.VIP_TAKEN) {
                return handToHuman(d, conv, msg.vipTakenForDay(c.date()));
            }
            d.setSlotTime(null);
            d.setOfferedTimes(csv(c.alternatives()));
            return ask(d, A_CHANGES, msg.reasonText(c));
        }
        deleteDraft(d);
        return Result.reply(msg.modified(o.reservation(), o.priceDelta()));
    }

    private Result continueCancel(ReservationDraftEntity d, Extraction x, String phone) {
        String prev = d.getAwaiting();
        if (x.discard() || (x.no() && A_CONFIRM.equals(prev))) return discardManage(d);

        if (d.getTargetReservationId() == null) {
            List<ReservationEntity> list = reservationService.findUpcomingActiveByPhone(phone);
            if (list.isEmpty()) {
                deleteDraft(d);
                return Result.reply(msg.noReservations());
            }
            ReservationEntity t = pickReservation(list, x);
            if (t == null) return ask(d, A_RESERVATION, msg.whichReservation(list, "cancelar"));
            d.setTargetReservationId(t.getId());
            return ask(d, A_CONFIRM, msg.cancelPrompt(t));
        }

        if (A_CONFIRM.equals(prev) && x.yes()) {
            ReservationEntity r = reservationService.cancel(d.getTargetReservationId(), Actor.customer(phone),
                    "Cancelada por el cliente (WhatsApp)", phone);
            deleteDraft(d);
            return Result.reply(msg.cancelled(r));
        }
        return ask(d, A_CONFIRM, msg.cancelPrompt(reservationService.getById(d.getTargetReservationId())));
    }

    private Result discardManage(ReservationDraftEntity d) {
        deleteDraft(d);
        return Result.reply("Perfecto, dejé tu reserva como estaba 😊");
    }

    private Result showReservations(String phone, Extraction x) {
        List<ReservationEntity> list = reservationService.findUpcomingActiveByPhone(phone);
        if (list.isEmpty()) return Result.reply(msg.noReservations());
        if (x.reservationNumber() != null) {
            Optional<ReservationEntity> one = list.stream()
                    .filter(r -> x.reservationNumber().equals(r.getReservationNumber())).findFirst();
            if (one.isPresent()) return Result.reply("Esta es tu reserva:\n" + msg.reservationLine(one.get()));
        }
        return Result.reply(msg.reservationList(list));
    }

    private ReservationEntity pickReservation(List<ReservationEntity> list, Extraction x) {
        if (x.reservationNumber() != null) {
            return list.stream().filter(r -> x.reservationNumber().equals(r.getReservationNumber()))
                    .findFirst().orElse(null);
        }
        if (x.ordinal() > 0 && x.ordinal() <= list.size()) return list.get(x.ordinal() - 1);
        if (x.ordinal() == -1) return list.get(list.size() - 1);
        return list.size() == 1 ? list.get(0) : null;
    }

    // ══════════════════════════════════════════════════════════════════════
    // Borrador y utilidades
    // ══════════════════════════════════════════════════════════════════════

    private Optional<ReservationDraftEntity> activeDraft(UUID conversationId) {
        Optional<ReservationDraftEntity> opt = drafts.findByConversationId(conversationId);
        if (opt.isPresent() && opt.get().getUpdatedAt() != null
                && opt.get().getUpdatedAt().isBefore(calendar.nowDateTime().minusMinutes(DRAFT_TTL_MINUTES))) {
            log.info("[RESERVATION] draft expired conversationId={}", conversationId);
            deleteDraft(opt.get());
            return Optional.empty();
        }
        return opt;
    }

    private ReservationDraftEntity newDraft(ConversationEntity conv, Mode mode) {
        var now = calendar.nowDateTime();
        return ReservationDraftEntity.builder()
                .conversationId(conv.getId()).mode(mode).createdAt(now).updatedAt(now).build();
    }

    private Result ask(ReservationDraftEntity d, String awaiting, String text) {
        d.setAwaiting(awaiting);
        d.setUpdatedAt(calendar.nowDateTime());
        drafts.save(d);
        return Result.reply(text);
    }

    /** Igual que {@link #ask}, pero además envía una encuesta (poll) de WhatsApp con opciones. */
    private Result ask(ReservationDraftEntity d, String awaiting, String text, Poll poll) {
        d.setAwaiting(awaiting);
        d.setUpdatedAt(calendar.nowDateTime());
        drafts.save(d);
        return Result.reply(text, poll);
    }

    private Poll poll(String name, List<String> options) {
        return new Poll(name, options, 1);
    }

    private List<String> partyOptions() {
        List<String> options = new ArrayList<>();
        for (int i = 1; i <= 11; i++) options.add(i + (i == 1 ? " persona" : " personas"));
        options.add("Más de 11");
        return options;
    }

    private List<String> vipPartyOptions(int max) {
        // VIP en rangos (máx. 15 por configuración): menos opciones, misma lógica de cupo.
        return List.of("1 a 5 personas", "5 a 8 personas", "8 a " + Math.min(max, 15) + " personas");
    }

    private List<String> celebrationOptions() {
        return List.of(
                "Cumpleaños hombre",
                "Cumpleaños mujer",
                "Aniversario",
                "Grado",
                "Primera comunión",
                "Solo guardar el espacio");
    }

    private List<String> dateOptions(ReservationType type) {
        return calendar.nextBookableDays(calendar.today(), 6, settingsService.get(), type)
                .stream().map(msg::dateCap).toList();
    }

    private List<String> honoreeOptions() {
        List<String> options = new ArrayList<>();
        for (int i = 1; i <= 6; i++) options.add(i + (i == 1 ? " homenajeado" : " homenajeados"));
        options.add("Más de 6");
        return options;
    }

    private void deleteDraft(ReservationDraftEntity d) {
        drafts.delete(d);
        drafts.flush(); // el DELETE debe ejecutarse antes de un posible INSERT de otro borrador (unique conversation_id)
    }

    /** ¿El mensaje trae justo el dato que el bot estaba esperando (fecha, hora, personas...)? */
    private boolean answersAwaited(ReservationDraftEntity d, Extraction x) {
        String awaiting = d.getAwaiting() == null ? "" : d.getAwaiting();
        return switch (awaiting) {
            case A_PARTY -> x.partySize() != null;
            case A_DATE -> x.date().status() != DateExpressionResolver.Status.NONE;
            case A_TIME, A_TIME_ANY -> x.time().hasTime() || x.time().hasPeriod();
            case A_NAME -> x.customerName() != null;
            case A_TYPE -> x.type() != null;
            case A_CELEBRATION, A_BIRTHDAY_GENDER, A_HONOREES, A_DECORATION, A_PERSON_TYPE -> true;
            case A_RESERVATION -> x.reservationNumber() != null || x.ordinal() != 0;
            case A_CHANGES -> x.hasBookingData();
            default -> false;
        };
    }

    /** Lo que se le recuerda al cliente tras responder una pregunta ajena. */
    /** "hola", "buenas tardes", "holaa" — sin pregunta ni otro contenido. */
    static boolean isBareGreeting(String text) {
        if (text == null) return false;
        String n = TextNormalizer.normalize(text).replaceAll("[^a-z ]", " ").replaceAll("\\s+", " ").trim();
        return n.matches("(hola+|holi|ola|buenas|buen dia|buenos dias|buenas tardes|buenas noches|hey|que mas|saludos)"
                + "( (como estas|como estan|que tal|amigo|amiga|senor|senora|veci|vecino|vecina))?");
    }

    /** "Otro día", "otra fecha", "ninguno de esos días", "entre semana"… sin decir una fecha concreta. */
    static boolean wantsAnotherDay(String text) {
        if (text == null) return false;
        String n = TextNormalizer.normalize(text);
        return n.matches(".*\\b(otro dia|otra fecha|otros dias|otras fechas|ninguno de esos|ninguna de esas|"
                + "ninguno me sirve|ninguna me sirve|no me sirve ninguno|no puedo esos dias|no puedo ese dia|"
                + "entre semana|otro dia de la semana)\\b.*");
    }

    /** "otra hora", "otro horario", "más tarde", "ninguna me sirve", "en la noche"… sin decir la hora. */
    static boolean wantsAnotherTime(String text) {
        if (text == null) return false;
        String n = TextNormalizer.normalize(text);
        return n.matches(".*\\b(otra hora|otro horario|otra hora diferente|otra franja|otro turno|mas tarde|mas temprano|en la noche|"
                + "por la noche|en la tarde|ninguna (me|nos) sirve|ninguno (me|nos) sirve|no me sirve|no nos sirve|"
                + "no me sirven|ninguna de esas|ninguno de esos|ninguna|ninguno|otra diferente|una diferente)\\b.*");
    }

    private String reminder(ReservationDraftEntity d) {
        String subject = switch (d.getMode()) {
            case CREATE -> "tu reserva";
            case MODIFY -> "el cambio de tu reserva";
            case CANCEL -> "la cancelación de tu reserva";
        };
        return "¿Seguimos con " + subject + "? " + promptFor(d);
    }

    private String promptFor(ReservationDraftEntity d) {
        String awaiting = d.getAwaiting() == null ? "" : d.getAwaiting();
        return switch (awaiting) {
            case A_PARTY -> "¿Para cuántas personas sería?";
            case A_DATE -> "¿Para qué día te gustaría?";
            case A_TIME, A_TIME_ANY -> d.getSlotDate() != null
                    ? "¿A qué hora del " + msg.date(d.getSlotDate()) + " te gustaría?" : "¿A qué hora te gustaría?";
            case A_NAME -> "¿A nombre de quién dejo la reserva?";
            case A_TYPE -> "¿Prefieres una reserva normal?";
            case A_CELEBRATION -> "¿Cuál es el motivo? Cumpleaños, aniversario, grado, primera comunión "
                    + "o solo guardar el espacio.";
            case A_BIRTHDAY_GENDER -> "¿El cumpleaños es de hombre o de mujer?";
            case A_HONOREES -> "¿Cuántos homenajeados son?";
            case A_DECORATION -> "¿Quieres decoración y postre?";
            case A_PERSON_TYPE -> "¿Eres persona natural o miembro de la Policía Nacional?";
            case A_RESERVATION -> "¿Cuál reserva? Dime el número (por ejemplo #1001).";
            case A_CHANGES -> "¿Qué quieres cambiar: la fecha, la hora o el número de personas?";
            case A_CONFIRM -> d.getMode() == Mode.CREATE && d.getSlotDate() != null && d.getSlotTime() != null
                    ? "Tengo " + msg.date(d.getSlotDate()) + " " + msg.atTime(d.getSlotTime()) + ", "
                    + d.getPartySize() + " personas. Responde *sí* para confirmar o *no* para dejarlo así."
                    : "Responde *sí* para confirmar o *no* para dejarlo así.";
            default -> "Cuéntame qué datos de la reserva quieres darme.";
        };
    }

    /** Resuelve "la primera / la última / sí" contra las horas ofrecidas en el turno anterior. */
    private LocalTime pickOffered(ReservationDraftEntity d, Extraction x) {        List<LocalTime> offered = parseTimes(d.getOfferedTimes());
        if (offered.isEmpty()) return null;
        if (x.ordinal() == -1) return offered.get(offered.size() - 1);
        if (x.ordinal() > 0 && x.ordinal() <= offered.size()) return offered.get(x.ordinal() - 1);
        if (x.yes() && offered.size() == 1) return offered.get(0);
        return null;
    }

    /**
     * Cuando la encuesta no llega (chats @lid) el cliente responde con el número de la opción
     * mostrada como texto: se traduce a la etiqueta de esa opción para que el resto del flujo la entienda.
     */
    private String pollOptionText(ReservationDraftEntity d, String text) {
        if (d == null || d.getAwaiting() == null || text == null) return text;
        // Para preguntas numéricas (personas, homenajeados) el número es la respuesta literal,
        // no el índice de la opción. Si lo mapeáramos ("12" → "Más de 11"), la pregunta de
        // "cuántas personas exactamente" entraba en bucle sin registrar el número.
        if (A_PARTY.equals(d.getAwaiting()) || A_HONOREES.equals(d.getAwaiting())) return text;
        String n = TextNormalizer.normalize(text).trim();
        if (!n.matches("\\d{1,2}")) return text;
        List<String> options = switch (d.getAwaiting()) {
            case A_CELEBRATION -> celebrationOptions();
            case A_BIRTHDAY_GENDER -> List.of("Hombre", "Mujer");
            case A_DECORATION -> List.of("Sí", "No");
            case A_PERSON_TYPE -> List.of("Persona natural", "Miembro de la Policía Nacional");
            case A_CONFIRM -> List.of("Sí", "No");
            case A_TYPE -> d.getReservationType() == null
                    ? List.of("Reserva normal", "VIP privado")
                    : List.of("Sí, reserva normal", "No");
            case A_DATE -> dateOptions(d.getReservationType() != null ? d.getReservationType() : ReservationType.NORMAL);
            default -> List.of();
        };
        int idx = Integer.parseInt(n);
        return idx >= 1 && idx <= options.size() ? options.get(idx - 1) : text;
    }

    /**
     * "1", "2"... contra la lista numerada de horas ofrecidas.
     * Es el camino de respaldo cuando la encuesta (poll) no se pudo descifrar y el bot
     * mandó las opciones como texto.
     */
    private LocalTime pickOfferedByNumber(ReservationDraftEntity d, String text) {
        if (text == null) return null;
        String n = TextNormalizer.normalize(text).trim();
        if (!n.matches("\\d{1,2}")) return null;
        List<LocalTime> offered = parseTimes(d.getOfferedTimes());
        int idx = Integer.parseInt(n);
        return idx >= 1 && idx <= offered.size() ? offered.get(idx - 1) : null;
    }

    private List<LocalTime> filterPeriod(List<LocalTime> slots, TimeExpressionResolver.Period p) {
        if (p == null) return slots;
        return slots.stream().filter(t -> switch (p) {
            case MORNING -> t.isBefore(LocalTime.NOON);
            case AFTERNOON -> !t.isBefore(LocalTime.NOON) && t.isBefore(LocalTime.of(18, 0));
            case EVENING -> !t.isBefore(LocalTime.of(18, 0));
        }).toList();
    }

    private List<LocalTime> limit(List<LocalTime> slots) {
        return slots.size() > MAX_OFFERED ? new ArrayList<>(slots.subList(0, MAX_OFFERED)) : slots;
    }

    private static String csv(List<LocalTime> times) {
        if (times == null || times.isEmpty()) return null;
        return times.stream().map(LocalTime::toString).collect(Collectors.joining(","));
    }

    private static List<LocalTime> parseTimes(String csv) {
        List<LocalTime> out = new ArrayList<>();
        if (csv == null || csv.isBlank()) return out;
        for (String part : csv.split(",")) {
            try {
                out.add(LocalTime.parse(part.trim()));
            } catch (Exception ignored) { /* valor corrupto: se ignora */ }
        }
        return out;
    }

    private static String orJoin(List<String> items) {
        if (items.size() <= 1) return String.join("", items);
        return String.join(", ", items.subList(0, items.size() - 1)) + " o " + items.get(items.size() - 1);
    }

    private static Long firstNumber(String s) {
        var m = java.util.regex.Pattern.compile("#?(\\d{4,7})").matcher(s);
        return m.find() ? Long.parseLong(m.group(1)) : null;
    }

    /** Enmascara teléfonos en logs: 300xxxx567. */
    private static String mask(String phone) {
        if (phone == null || phone.length() < 7) return "***";
        return phone.substring(0, 3) + "xxxx" + phone.substring(phone.length() - 3);
    }
}

package com.whatsappmvp.application.service;

import com.whatsappmvp.domain.enums.ConversationStatus;
import com.whatsappmvp.domain.enums.MessageDirection;
import com.whatsappmvp.domain.enums.MessageType;
import com.whatsappmvp.domain.enums.ProcessedBy;
import com.whatsappmvp.application.reservation.ReservationConversationService;
import com.whatsappmvp.application.reservation.ReservationConversationService.Poll;
import com.whatsappmvp.application.reservation.TextNormalizer;
import com.whatsappmvp.config.AppProperties;
import com.whatsappmvp.infrastructure.client.OpenAIServiceClient;
import com.whatsappmvp.infrastructure.client.WhatsAppServiceClient;
import com.whatsappmvp.infrastructure.client.WhatsAppUnavailableException;
import com.whatsappmvp.infrastructure.persistence.entity.*;
import com.whatsappmvp.infrastructure.persistence.jpa.*;
import com.whatsappmvp.infrastructure.websocket.WebSocketEventPublisher;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * ============================================================
 * MESSAGE PROCESSING SERVICE — Núcleo del sistema
 * ============================================================
 *
 * Implementa el pipeline completo de procesamiento de mensajes entrantes:
 *
 * 1. Rate limit check        → ¿spam?
 * 2. Contacto bloqueado      → ignorar
 * 3. Horario laboral         → mensaje fuera de horario
 * 4. Estado conversación     → HUMAN_TAKEOVER → no automatizar
 * 5. Motor híbrido:
 *    A. Keywords             → respuesta directa
 *    B. FAQ engine           → respuesta FAQ
 *    C. AI fallback          → OpenAI
 * 6. Persistir mensaje + respuesta en BD
 * 7. Publicar evento WebSocket al dashboard
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MessageProcessingService {

    private static final String ACTION_HUMAN_TRANSFER_OFFERED = "HUMAN_TRANSFER_OFFERED";

    /** Primera palabra que delata una pregunta cuando el mensaje no trae "?". */
    private static final java.util.Set<String> QUESTION_OPENERS = java.util.Set.of(
            "cuanto", "cuando", "donde", "cual", "cuales", "que", "quien", "quienes", "como",
            "tienen", "tiene", "hacen", "hace", "puedo", "pueden", "existe", "existen", "habra",
            "don", "cualquier", "sabes");

    // Per-phone lock registry — serializa mensajes del mismo usuario
    private final ConcurrentHashMap<String, Object> phoneLocks = new ConcurrentHashMap<>();

    private final RateLimitService rateLimitService;
    private final BusinessHoursService businessHoursService;
    private final KeywordMatchingService keywordMatchingService;
    private final FaqMatchingService faqMatchingService;
    private final AIService aiService;
    private final WhatsAppServiceClient whatsAppClient;
    private final WebSocketEventPublisher wsPublisher;
    private final HumanTransferService humanTransferService;
    private final PushNotificationService pushNotificationService;
    private final AppProperties props;

    private final ContactJpaRepository contactRepository;
    private final ConversationJpaRepository conversationRepository;
    private final MessageJpaRepository messageRepository;
    private final BusinessConfigJpaRepository businessConfigRepository;
    private final ReservationConversationService reservationConversation;
    private final TransactionTemplate transactionTemplate;
    private final com.whatsappmvp.application.owner.OwnerRelayService ownerRelay;
    private final com.whatsappmvp.infrastructure.client.TranscriptionClient transcriptionClient;
    private final com.whatsappmvp.application.owner.ReviewService reviewService;

    /**
     * Punto de entrada principal — llamado por WebhookController.
     *
     * @param phone       Número del remitente (ej: 573001234567)
     * @param remoteJid   JID completo de WhatsApp (ej: 573001234567@s.whatsapp.net o xxx@lid)
     * @param displayName Nombre en WhatsApp del remitente
     * @param content     Texto del mensaje
     * @param waMessageId ID original de WhatsApp
     * @param messageType Tipo de mensaje (TEXT, IMAGE, etc.)
     */
    public void processIncomingMessage(String phone, String remoteJid, String displayName, String content,
                                       String waMessageId, MessageType messageType) {
        processIncomingMessage(phone, remoteJid, displayName, content, waMessageId, messageType, null, null);
    }

    /**
     * Igual que el anterior, con el adjunto (imagen/PDF en base64) cuando el cliente envía un comprobante de pago.
     */
    public void processIncomingMessage(String phone, String remoteJid, String displayName, String content,
                                       String waMessageId, MessageType messageType,
                                       String mediaBase64, String mediaMimeType) {
        // Nota de voz: se pasa a texto ANTES de todo y desde ahí se procesa como un mensaje escrito
        // (reservas, FAQ, IA...). Se hace fuera del lock: la transcripción tarda 1-2 s.
        boolean voiceNote = false;
        if (messageType == MessageType.AUDIO && mediaBase64 != null && !mediaBase64.isBlank()) {
            try {
                var text = transcriptionClient.transcribe(java.util.Base64.getDecoder().decode(mediaBase64), mediaMimeType);
                if (text.isPresent()) {
                    content = text.get();
                    messageType = MessageType.TEXT;
                    mediaBase64 = null;
                    mediaMimeType = null;
                    voiceNote = true;
                }
            } catch (Exception e) {
                log.warn("[Pipeline] Nota de voz no transcrita: {}", e.getMessage());
            }
        }
        final String fContent = content;
        final MessageType fType = messageType;
        final String fMedia = mediaBase64;
        final String fMime = mediaMimeType;
        final boolean fVoice = voiceNote;

        // Serializar por número de teléfono — evita race conditions
        Object lock = phoneLocks.computeIfAbsent(phone, k -> new Object());
        List<PendingSend> pendingSends;

        // FASE 1: DB operations — bajo lock y transacción
        // Persiste inbound + outbound, actualiza conversación, encola respuestas
        // El candado ya NO se borra al terminar: si se borraba, un tercer mensaje creaba un candado nuevo
        // y corría en paralelo con el segundo. El webhook además los encola por contacto (PerContactTaskQueue).
        synchronized (lock) {
            pendingSends = new ArrayList<>();
            transactionTemplate.executeWithoutResult(status -> {
                processMessageInTransaction(phone, remoteJid, displayName, fContent, waMessageId, fType,
                        fMedia, fMime, fVoice, pendingSends);
            });
        }
        // ← Lock SUELTO. Otro mensaje del mismo teléfono puede empezar a procesar

        // FASE 2: External calls — FUERA de lock y transacción
        // Sleep + WhatsApp API — no bloquea otros mensajes del mismo teléfono
        for (PendingSend ps : pendingSends) {
            try {
                // Delay humano aleatorio configurable (prod 5-10s; local 0 para pruebas).
                // Se espera ANTES de tomar un cupo de envío: antes la espera ocupaba uno de los 3 cupos
                // globales y en hora pico salían ~24 respuestas por minuto para todos los clientes.
                long delayMin = props.getOutbound().getDelayMinMs();
                long delayMax = props.getOutbound().getDelayMaxMs();
                long delayMs = delayMax <= delayMin ? delayMin
                        : delayMin + (long) (Math.random() * (delayMax - delayMin));
                if (delayMs > 0) {
                    Thread.sleep(delayMs);
                }
                rateLimitService.acquireOutbound(phone);
                try {
                    sendWithRetry(ps);
                } finally {
                    rateLimitService.releaseOutbound(phone);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (Exception e) {
                log.error("[Pipeline] Failed to send WhatsApp message to {}: {}", ps.targetJid(), e.getMessage());
                markFailed(ps);
            }
        }
    }

    /** Envía un paquete pendiente. Solo reintenta si WhatsApp no estaba conectado: así no se duplica nada. */
    private void sendWithRetry(PendingSend ps) throws InterruptedException {
        for (int attempt = 0; ; attempt++) {
            try {
                sendPacket(ps);
                return;
            } catch (WhatsAppUnavailableException e) {
                if (attempt >= RETRY_WAITS_MS.length) {
                    throw e;
                }
                log.warn("[Pipeline] WhatsApp no conectado; reintento {}/{} para {} en {}s",
                        attempt + 1, RETRY_WAITS_MS.length, ps.targetJid(), RETRY_WAITS_MS[attempt] / 1000);
                Thread.sleep(RETRY_WAITS_MS[attempt]);
            }
        }
    }

    private void sendPacket(PendingSend ps) {
        if (ps.text() != null) {
            whatsAppClient.sendText(ps.targetJid(), ps.text());
        }
        if (ps.poll() != null) {
            whatsAppClient.sendPoll(ps.targetJid(), ps.poll().name(), ps.poll().options(),
                    ps.poll().selectableCount());
        }
        if (ps.location() != null) {
            whatsAppClient.sendLocation(ps.targetJid(), ps.location().latitude(),
                    ps.location().longitude(), ps.location().name());
        }
    }

    /** Un mensaje que no salió queda visible en el dashboard como FAILED (antes quedaba en QUEUED para siempre). */
    private void markFailed(PendingSend ps) {
        if (ps.messageId() == null) return;
        try {
            messageRepository.findById(ps.messageId()).ifPresent(m -> {
                m.setStatus("FAILED");
                messageRepository.save(m);
            });
        } catch (Exception e) {
            log.warn("[Pipeline] No se pudo marcar como FAILED el mensaje {}: {}", ps.messageId(), e.getMessage());
        }
    }

    private void processMessageInTransaction(String phone, String remoteJid, String displayName, String content,
                                              String waMessageId, MessageType messageType,
                                              String mediaBase64, String mediaMimeType, boolean voiceNote,
                                              List<PendingSend> pendingSends) {
        log.info("[Pipeline] Processing message from: {} | type: {} | content: '{}'",
                phone, messageType, content != null ? content.substring(0, Math.min(50, content.length())) : "");

        // ── PASO 2: Obtener o crear contacto ──────────────────────────────────
        if (waMessageId != null && !waMessageId.isBlank()) {
            if (messageRepository.existsByWaMessageId(waMessageId)) {
                log.info("[Pipeline] Duplicate message {} — ignoring", waMessageId);
                return;
            }
        }

        // ── PASO 2.4: Ignorar eventos sin contenido real ─────────────────────
        // Baileys puede emitir mensajes de protocolo/recibos con messageType UNKNOWN y sin texto.
        // No son mensajes del cliente: no deben crear contactos ni consumir el rate limit.
        boolean emptyUnknown = (messageType == null || messageType == MessageType.UNKNOWN)
                && (content == null || content.isBlank())
                && (mediaBase64 == null || mediaBase64.isBlank());
        if (emptyUnknown) {
            log.info("[Pipeline] Ignoring empty/unknown event for {} | waMessageId={}", phone, waMessageId);
            return;
        }

        // ── PASO 3: Obtener o crear contacto ──────────────────────────────────
        ContactEntity contact = getOrCreateContact(phone, displayName);

        if (Boolean.TRUE.equals(contact.getIsBlocked())) {
            log.info("[Pipeline] Contact is blocked: {} — ignoring", phone);
            return;
        }

        // ── PASO 4: Obtener o crear conversación ──────────────────────────────
        boolean[] isNewConversation = {false};
        ConversationEntity conversation = getOrCreateConversation(contact, isNewConversation);

        // Actualizar remoteJid si es nuevo o cambió
        if (remoteJid != null && !remoteJid.isBlank()
                && (conversation.getRemoteJid() == null || !conversation.getRemoteJid().equals(remoteJid))) {
            conversation.setRemoteJid(remoteJid);
            conversationRepository.save(conversation);
        }

        // ── PASO 2.5: Rate Limit ──────────────────────────────────────────────
        if (!rateLimitService.isAllowed(phone)) {
            log.warn("[Pipeline] Rate limit exceeded for: {} — sending notice", phone);
            sendAndPersistResponse(conversation, remoteJid,
                "Estás enviando muchos mensajes. Por favor espera un momento y vuelve a intentar.",
                ProcessedBy.SYSTEM, 0, pendingSends);
            return;
        }

        // ── PASO 4: Persistir mensaje INBOUND ─────────────────────────────────
        // Nota de voz transcrita: en el panel se ve con 🎤 para saber que fue un audio
        MessageEntity inboundMessage = persistMessage(conversation, waMessageId,
                MessageDirection.INBOUND, voiceNote ? "🎤 " + content : content, messageType, null, 0);

        // ¿Es el primer mensaje de este contacto (aunque la conversación se haya recreado)?
        // Así un "Hola" posterior no vuelve a mandar ubicación + bienvenida completa.
        boolean firstEverContact = messageRepository.countByContactId(contact.getId()) <= 1;

        // Actualizar last_seen del contacto
        contact.setLastSeen(LocalDateTime.now());
        contactRepository.save(contact);

        // Actualizar conversación
        conversation.setLastMessageAt(LocalDateTime.now());
        conversation.setUnreadCount(conversation.getUnreadCount() + 1);
        conversationRepository.save(conversation);

        // Publicar evento al dashboard
        wsPublisher.publishNewMessage(buildMessageEvent(inboundMessage, phone, displayName));
        wsPublisher.publishConversationUpdate(buildConversationEvent(conversation));

        // Notificación push al celular/PC del operador (aunque la app esté cerrada)
        try {
            pushNotificationService.notifyIncomingMessage(
                    conversation, displayName, phone, content, messageType, isNewConversation[0]);
        } catch (Exception e) {
            log.debug("[Pipeline] Push notification skipped: {}", e.getMessage());
        }

        // ── PASO 5: Si está en HUMAN_TAKEOVER, no automatizar ─────────────────
        if (ConversationStatus.HUMAN_TAKEOVER.equals(conversation.getStatus())) {
            log.info("[Pipeline] Conversation {} is in HUMAN_TAKEOVER — skipping automation", conversation.getId());
            // El dueño atiende por WhatsApp: le llega lo que el cliente sigue escribiendo
            try {
                ownerRelay.forwardCustomerMessage(conversation, voiceNote ? "🎤 " + content : content, messageType);
            } catch (Exception e) {
                log.warn("[Pipeline] No se pudo reenviar al dueño: {}", e.getMessage());
            }
            return;
        }

        String normalizedContent = content != null ? content.trim().toLowerCase() : "";

        // ── PASO 5.4: Respuesta a la encuesta de reseña (día siguiente a la visita) ──
        // Si el mensaje no es una calificación, la encuesta se olvida y el mensaje sigue el flujo normal.
        if (reviewService.isWaitingForReview(conversation)) {
            var reviewReply = reviewService.handleAnswer(conversation, content);
            if (reviewReply.isPresent()) {
                sendAndPersistResponse(conversation, remoteJid, reviewReply.get(), ProcessedBy.SYSTEM, 0, pendingSends);
                return;
            }
        }

        // ── PASO 5.45: Responder a oferta de asesor ──────────────────────────
        // Si la IA ofreció conectar con asesor y el cliente dice "si", ejecutar transferencia real
        if (ACTION_HUMAN_TRANSFER_OFFERED.equals(conversation.getPendingAction())) {
            // Normalizado sin acentos ni puntuación: "Sí, necesito ayuda" → "si necesito ayuda".
            String nAccent = TextNormalizer.normalize(content);
            boolean isAccept = nAccent.equals("si") || nAccent.equals("dale") || nAccent.equals("ok") ||
                    nAccent.equals("claro") || nAccent.equals("por favor") ||
                    nAccent.startsWith("si ") || nAccent.contains("necesito ayuda") ||
                    nAccent.contains("necesito un asesor") || nAccent.contains("si quiero");
            boolean isReject = nAccent.equals("no") || nAccent.equals("no gracias") ||
                    nAccent.contains("no quiero") || nAccent.contains("olvidalo") ||
                    nAccent.startsWith("no ") || nAccent.contains("todo claro") || nAccent.contains("entendido");

            if (isAccept) {
                log.info("[Pipeline] User accepted human transfer offer → executing transfer");
                // El motor de reservas guarda por qué ofreció el asesor ("reason":"GRUPO_GRANDE"): el dueño lo ve.
                String offerReason = offerReason(conversation.getPendingActionData());
                conversation.setPendingAction(null);
                conversation.setPendingActionData(null);
                conversationRepository.save(conversation);
                String transferMsg = humanTransferService.transferToHuman(conversation, offerReason, content);
                sendAndPersistResponse(conversation, remoteJid, transferMsg, ProcessedBy.SYSTEM, 0, pendingSends);
                return;
            } else if (isReject) {
                log.info("[Pipeline] User rejected human transfer offer → clearing pending action");
                conversation.setPendingAction(null);
                conversation.setPendingActionData(null);
                conversationRepository.save(conversation);
                sendAndPersistResponse(conversation, remoteJid,
                        "¡Perfecto! Sigo aquí para ayudarte con lo que necesites. 😊",
                        ProcessedBy.SYSTEM, 0, pendingSends);
                return;
            }
            // If neither accept nor reject, clear the pending action and continue normal pipeline
            log.info("[Pipeline] Clearing HUMAN_TRANSFER_OFFERED pending action (unrecognized response)");
            conversation.setPendingAction(null);
            conversation.setPendingActionData(null);
            conversationRepository.save(conversation);
        }

        // ── PASO 5.5: Comprobante de pago (imagen/PDF) ──────────────────────
        // Se asocia a la reserva pendiente de pago del cliente. Si no hay ninguna, sigue el flujo normal
        // (el archivo se deriva a un asesor más abajo).
        if (mediaBase64 != null && !mediaBase64.isBlank()
                && (messageType == MessageType.IMAGE || messageType == MessageType.DOCUMENT)) {
            try {
                byte[] bytes = java.util.Base64.getDecoder().decode(mediaBase64);
                var receiptReply = reservationConversation.handleReceipt(
                        conversation, phone, bytes, mediaMimeType, content, waMessageId);
                if (receiptReply.isPresent()) {
                    log.info("[Pipeline] Payment receipt registered for {}", phone);
                    sendAndPersistResponse(conversation, remoteJid, receiptReply.get(), ProcessedBy.SYSTEM, 0, pendingSends);
                    return;
                }
            } catch (IllegalArgumentException e) {
                log.warn("[Pipeline] Invalid base64 attachment from {}: {}", phone, e.getMessage());
            }
        }

        // ── PASO 5.55: Transferencia a humano (keywords) ─────────────────────
        // Va ANTES del motor de reservas: si el cliente pide un asesor, esa petición manda sobre cualquier
        // borrador de reserva en curso (si no, el motor respondería con el recordatorio y lo dejaría atrapado).
        // Hojas de vida / "¿están contratando?": eso lo decide el dueño, directo a su WhatsApp
        if (isJobInquiry(normalizedContent)) {
            log.info("[Pipeline] Job inquiry → owner");
            reservationConversation.discardDraft(conversation);
            String transferMsg = humanTransferService.transferToHuman(conversation, "EMPLEO", content);
            sendAndPersistResponse(conversation, remoteJid, transferMsg, ProcessedBy.SYSTEM, 0, pendingSends);
            return;
        }

        // Las únicas dos preguntas del menú que el bot no sabe: precio de bebidas y para cuántos alcanza la picada
        String ownerQuestion = ownerOnlyQuestion(normalizedContent);
        if (ownerQuestion != null) {
            log.info("[Pipeline] {} → owner", ownerQuestion);
            reservationConversation.discardDraft(conversation);
            String transferMsg = humanTransferService.transferToHuman(conversation, ownerQuestion, content);
            sendAndPersistResponse(conversation, remoteJid, transferMsg, ProcessedBy.SYSTEM, 0, pendingSends);
            return;
        }

        if (humanTransferService.hasTransferKeyword(normalizedContent)) {
            log.info("[Pipeline] HUMAN TRANSFER keyword detected → transferring to human");
            reservationConversation.discardDraft(conversation);
            String transferMsg = humanTransferService.transferToHuman(conversation, "KEYWORD", content);
            sendAndPersistResponse(conversation, remoteJid, transferMsg, ProcessedBy.SYSTEM, 0, pendingSends);
            return;
        }

        // ── PASO 5.6: MOTOR DE RESERVAS ─────────────────────────────────────
        // Crear / consultar / modificar / cancelar. El estado vive en reservation_drafts (PostgreSQL);
        // la disponibilidad y la creación las decide el backend. Lo que no es de reservas sigue el motor híbrido.
        if ((messageType == null || messageType == MessageType.TEXT || messageType == MessageType.UNKNOWN)
                && content != null && !content.isBlank()) {
            var reservationResult = reservationConversation.handleText(conversation, phone, content, waMessageId);
            switch (reservationResult.kind()) {
                case REPLY -> {
                    // El mensaje puede mezclar la reserva con otra pregunta
                    // ("reserva para 10 y voy con mi perro"): se contesta la FAQ primero
                    String engineText = withSideFaqAnswer(content, reservationResult.text());
                    sendAndPersistResponse(conversation, remoteJid, engineText,
                            ProcessedBy.SYSTEM, 0, pendingSends, reservationResult.poll());
                    return;
                }
                case QUESTION_WITH_REMINDER -> {
                    // Pregunta ajena durante una reserva: se responde y se conserva el borrador
                    if ((isMenuRequest(normalizedContent) || isPriceListRequest(normalizedContent))
                            && specificMenuFaq(content).isEmpty()) {
                        // El menú es un PDF: se envía y luego se retoma la reserva
                        sendMenuPdf(conversation, remoteJid, pendingSends, isPriceListRequest(normalizedContent)
                                ? "¡Claro! Aquí te mando el menú con los precios 🍽️"
                                : "📋 ¡Claro! Aquí tienes nuestro menú completo. 🍽️");
                        sendAndPersistResponse(conversation, remoteJid, reservationResult.text(),
                                ProcessedBy.SYSTEM, 0, pendingSends);
                        return;
                    }
                    // "ok", "gracias", "jaja" a mitad de la reserva: solo se retoma (no es una pregunta)
                    if (isSmallTalk(content)) {
                        sendAndPersistResponse(conversation, remoteJid, reservationResult.text(),
                                ProcessedBy.SYSTEM, 0, pendingSends);
                        return;
                    }
                    String answer = answerQuestionDuringReservation(conversation, content, remoteJid);
                    if (answer == null) {
                        // Ni FAQ ni IA la saben: se la pasa al encargado por WhatsApp (el borrador se conserva)
                        log.info("[Pipeline] Question during reservation without answer → owner");
                        String transferMsg = humanTransferService.transferToHuman(conversation, "SIN_RESPUESTA", content);
                        sendAndPersistResponse(conversation, remoteJid,
                                transferMsg + " Cuando te responda, seguimos con tu reserva.",
                                ProcessedBy.SYSTEM, 0, pendingSends);
                        return;
                    }
                    sendAndPersistResponse(conversation, remoteJid, answer + "\n\n" + reservationResult.text(),
                            ProcessedBy.SYSTEM, 0, pendingSends);
                    return;
                }
                case NOT_HANDLED -> { /* continúa con el motor híbrido */ }
            }
        }

        // ── PASO 5.62: Ubicación del restaurante ─────────────────────────────
        if (isLocationRequest(normalizedContent)) {
            log.info("[Pipeline] LOCATION request → sending restaurant location");
            String locationMsg = "📍 Estamos ubicados en:\n*BENDITO CHICHARRÓN*\nSibaté, Cundinamarca\n\n"
                    + "🚌 *En bus:* desde Bogotá toma uno hacia Soacha; en Soacha toma uno para Sibaté "
                    + "y bájate *después del túnel*.\n\nTe envío la ubicación exacta:";
            sendAndPersistResponse(conversation, remoteJid, locationMsg, ProcessedBy.SYSTEM, 0, pendingSends);
            queueLocation(conversation, remoteJid, pendingSends,
                    4.49083, -74.25944, "BENDITO CHICHARRÓN — Sibaté, Cundinamarca");
            return;
        }

        // ── PASO 5.65: Solicitud de menú — enviar PDF ─────────────────────────
        // Una pregunta concreta que menciona el menú ("¿tienen menú infantil?", "¿qué platos hay al barril?",
        // "¿qué tienen de tomar?") la contesta su FAQ; el PDF es para cuando piden la carta en general.
        if (isMenuRequest(normalizedContent) || isPriceListRequest(normalizedContent)) {
            var specific = specificMenuFaq(content);
            if (specific.isPresent()) {
                sendAndPersistResponse(conversation, remoteJid, specific.get(), ProcessedBy.FAQ, 0, pendingSends);
                return;
            }
            log.info("[Pipeline] MENU request → sending PDF");
            sendMenuPdf(conversation, remoteJid, pendingSends, isPriceListRequest(normalizedContent)
                    ? "¡Claro! Aquí te mando el menú con los precios 🍽️"
                    : "📋 ¡Claro! Aquí tienes nuestro menú completo. 🍽️");
            return;
        }

        // Solo procesar texto automáticamente (imágenes, docs, etc. → derivar a humano)
        // UNKNOWN con contenido de texto se procesa como texto (puede ser respuesta a mensaje)
        if (messageType != null && messageType != MessageType.TEXT && messageType != MessageType.UNKNOWN) {
            // Una nota de voz llega aquí solo si no se pudo transcribir (muy larga, sin voz, IA caída)
            String response = messageType == MessageType.AUDIO
                    ? "🎤 No alcancé a entender tu nota de voz. ¿Me lo escribes, por favor?"
                    // Foto, video o documento que no es un comprobante: lo revisa el encargado de verdad
                    : humanTransferService.transferToHuman(conversation, "ARCHIVO",
                            content != null && !content.isBlank() ? content : "(envió un archivo)");
            sendAndPersistResponse(conversation, remoteJid, response, ProcessedBy.SYSTEM, 0, pendingSends);
            return;
        }

        if (content == null || content.isBlank()) return;

        // boolean withinBusinessHours = businessHoursService.isWithinBusinessHours(); // DESHABILITADO

        // ── PASO 7: MOTOR HÍBRIDO ─────────────────────────────────────────────
        // Keywords y FAQs funcionan SIEMPRE (dentro o fuera de horario) y ANTES de la
        // bienvenida: si el primer mensaje del cliente es una pregunta ("¿tienen wifi?")
        // se contesta en vez de devolver solo el saludo.

        // 6.9 — "¿Están abiertos hoy?" / "¿abren mañana?": con la fecha y la hora reales
        var openingAnswer = OpeningHours.answer(content, LocalDateTime.now(java.time.ZoneId.of("America/Bogota")));
        if (openingAnswer.isPresent()) {
            sendAndPersistResponse(conversation, remoteJid, openingAnswer.get(), ProcessedBy.SYSTEM, 0, pendingSends);
            return;
        }

        // 7A — Keywords
        var keywordMatch = keywordMatchingService.findMatch(content);
        if (keywordMatch.isPresent()) {
            log.info("[Pipeline] KEYWORD match → sending response");
            sendAndPersistResponse(conversation, remoteJid, keywordMatch.get(), ProcessedBy.KEYWORD, 0, pendingSends);
            return;
        }

        // 7B — FAQ Engine
        var faqMatch = faqMatchingService.findMatch(content);
        if (faqMatch.isPresent()) {
            log.info("[Pipeline] FAQ match → sending response");
            sendAndPersistResponse(conversation, remoteJid, faqMatch.get(), ProcessedBy.FAQ, 0, pendingSends);
            return;
        }

        // ── PASO 6: Saludo de bienvenida (business_config.welcome_message) ──────
        // Va DESPUÉS de keywords/FAQ: si el primer mensaje es una pregunta con match,
        // se contesta. Si es pregunta sin match, se salta a la IA (paso 9) en vez de
        // devolver solo el saludo ("¿hacen domicilios?" no debe recibir el bienvenido).
        // El saludo configurado se manda también a quien ya había escrito antes: antes
        // recibía un "¡Hola de nuevo!" seco en vez del mensaje cálido configurado.
        if (!looksLikeQuestion(content) && (isGreeting(normalizedContent) || firstEverContact)) {
            String welcome = businessHoursService.getWelcomeMessage();
            sendAndPersistResponse(conversation, remoteJid, welcome, ProcessedBy.SYSTEM, 0, pendingSends);

            // Ubicación del restaurante DESPUÉS del saludo
            queueLocation(conversation, remoteJid, pendingSends,
                    4.49083, -74.25944, "BENDITO CHICHARRÓN — Sibaté, Cundinamarca");

            // NO continuar a IA — la bienvenida es la única respuesta
            return;
        }

        // ── PASO 8: Fuera de horario → mensaje de aviso ───────────────────────
        // DESHABILITADO — AI funciona 24/7
        // if (!withinBusinessHours) {
        //     log.info("[Pipeline] Outside business hours — sending off-hours message");
        //     String offHoursMsg = businessHoursService.getOffHoursMessage();
        //     sendAndPersistResponse(conversation, remoteJid, offHoursMsg, ProcessedBy.SYSTEM, 0, pendingSends);
        //     return;
        // }

        // ── PASO 8.2: Cortesías ("gracias", "ok", "jaja") → respuesta corta, sin IA ni encargado ──
        if (isSmallTalk(content)) {
            sendAndPersistResponse(conversation, remoteJid, "¡Con gusto! 😊 Si necesitas algo más, aquí estoy.",
                    ProcessedBy.SYSTEM, 0, pendingSends);
            return;
        }

        // ── PASO 8.5: Timeout — transferir a humano si pasó demasiado tiempo ──
        if (!firstEverContact && humanTransferService.isTimeoutTriggered(conversation)) {
            log.info("[Pipeline] Timeout triggered → transferring to human");
            String transferMsg = humanTransferService.transferToHuman(conversation, "TIMEOUT", content);
            sendAndPersistResponse(conversation, remoteJid, transferMsg, ProcessedBy.SYSTEM, 0, pendingSends);
            return;
        }

        // ── PASO 9: Dentro de horario — AI Fallback ────────────────────────

        // 9C — AI Fallback
        BusinessConfigEntity config = businessConfigRepository.findFirstByOrderByCreatedAtAsc().orElse(null);
        boolean aiEnabled = config == null || Boolean.TRUE.equals(config.getAiEnabled());

        if (aiEnabled) {
            log.info("[Pipeline] No rule/FAQ match → escalating to AI");
            try {
                OpenAIServiceClient.OpenAIResult aiResult = aiService.generateResponse(conversation.getId(), content);
                // ── PASO 9.02: La IA no sabe (o no está disponible) → directo al encargado por WhatsApp ──
                if (aiResult == null || aiResult.needsOwner()) {
                    log.info("[Pipeline] AI could not answer → transferring to owner");
                    String transferMsg = humanTransferService.transferToHuman(conversation, "SIN_RESPUESTA", content);
                    sendAndPersistResponse(conversation, remoteJid, transferMsg, ProcessedBy.SYSTEM, 0, pendingSends);
                    return;
                }
                sendAndPersistResponse(conversation, remoteJid, aiResult.getText(), ProcessedBy.AI, aiResult.getTokensUsed(), pendingSends);

                // ── PASO 9.05: Si la IA ofreció un asesor, trackear la oferta ──
                String aiResponseLower = aiResult.getText().toLowerCase();
                boolean offeredAdvisor = aiResponseLower.contains("asesor") ||
                        aiResponseLower.contains("conecte con") || aiResponseLower.contains("conectarte con") ||
                        aiResponseLower.contains("comunico con") || aiResponseLower.contains("comunicarte con") ||
                        aiResponseLower.contains("hablar con") || aiResponseLower.contains("persona del restaurante");

                if (offeredAdvisor) {
                    log.info("[Pipeline] AI offered human transfer → setting HUMAN_TRANSFER_OFFERED pending action");
                    conversation.setPendingAction(ACTION_HUMAN_TRANSFER_OFFERED);
                    conversation.setPendingActionData("{\"offer\":true}");
                    conversationRepository.save(conversation);
                }

                // ── PASO 9.1: Verificar sentimiento después de responder ────────
                List<Map<String, String>> history = new ArrayList<>();
                if (humanTransferService.isFrustrated(content, history)) {
                    log.info("[Pipeline] AI detected frustration → transferring to human");
                    String transferMsg = humanTransferService.transferToHuman(conversation, "FRUSTRATION", content);
                    sendAndPersistResponse(conversation, remoteJid, transferMsg, ProcessedBy.SYSTEM, 0, pendingSends);
                }
            } catch (Exception e) {
                log.error("[Pipeline] AI call failed: {}", e.getMessage());
                String transferMsg = humanTransferService.transferToHuman(conversation, "SIN_RESPUESTA", content);
                sendAndPersistResponse(conversation, remoteJid, transferMsg, ProcessedBy.SYSTEM, 0, pendingSends);
            }
        } else {
            // IA apagada en el panel: lo que no está en las respuestas del bot lo contesta el encargado
            log.info("[Pipeline] AI disabled and no match found → owner");
            String transferMsg = humanTransferService.transferToHuman(conversation, "SIN_RESPUESTA", content);
            sendAndPersistResponse(conversation, remoteJid, transferMsg, ProcessedBy.SYSTEM, 0, pendingSends);
        }
    }

    // ── Métodos auxiliares ─────────────────────────────────────────────────────

    private static final java.util.regex.Pattern SMALL_TALK = java.util.regex.Pattern.compile(
            "(ok+|okey|okay|oki|vale|listo|dale|bueno|perfecto|entendido|super|genial|excelente|chevere|"
            + "gracias|muchas gracias|mil gracias|grac|ty|thanks|muy amable|que amable|bendiciones|dios le pague|"
            + "ja(ja)+|je(je)+|jsjs+|xd|ah ok|ah bueno|ya|ya veo|esta bien|todo bien|de una|listo gracias|"
            + "ok gracias|perfecto gracias|vale gracias|dale gracias|bueno gracias|gracias a usted|a ti|igualmente)"
            + "( (muchas gracias|gracias|amigo|amiga|veci|senor|senora))?");

    private static final java.util.regex.Pattern JOB = java.util.regex.Pattern.compile(
            ".*\\b(busco trabajo|buscando trabajo|busco empleo|buscando empleo|necesitan personal|necesitan gente|"
            + "estan contratando|estan necesitando personal|contratan personal|hoja de vida|hojas de vida|vacante|vacantes|"
            + "trabajar con ustedes|trabajar alla|trabajar ahi|trabajar en el restaurante|oportunidad de trabajo|"
            + "oferta de trabajo|ofertas de trabajo|ofertas de empleo|hay trabajo|hay empleo|dan trabajo|necesitan meser[oa]s?|"
            + "necesitan cociner[oa]s?)\\b.*");

    private static final java.util.regex.Pattern PRICE_WORDS = java.util.regex.Pattern.compile(
            ".*\\b(cuanto vale|cuanto valen|cuanto cuesta|cuanto cuestan|cuanto sale|cuanto salen|cuanto es|"
            + "a como|a cuanto|precio|precios|valor|valores|que vale|que valen|cuanto cobran)\\b.*");
    private static final java.util.regex.Pattern DRINK_WORDS = java.util.regex.Pattern.compile(
            ".*\\b(cervezas?|polas?|cocteles?|coctel|cocteleria|coctails?|cocktails?|tragos?|licor|licores|"
            + "aguardiente|guaro|ron|whisky|vino|vinos|jugos?|limonadas?|gaseosas?|agua|bebidas?|micheladas?|"
            + "refajos?|botellas?|cervecita|traguito)\\b.*");
    private static final java.util.regex.Pattern PICADA = java.util.regex.Pattern.compile(".*\\bpicadas?\\b.*");
    private static final java.util.regex.Pattern PICADA_PORTION = java.util.regex.Pattern.compile(
            ".*\\b(cuant[oa]s personas|cuant[oa]s comen|cuanta gente|para cuant[oa]s|alcanza|alcanzan|alcanzara|"
            + "rinde|rinden|porcion|porciones|tamano|que tan grande|es grande|son grandes|sirve para|"
            + "comen cuant[oa]s|comen (\\d+|dos|tres|cuatro|cinco|seis)|"
            + "picadas?( (\\d|uno|dos|tres))?( (es|sirve|alcanza|rinde|da))? para (\\d+|dos|tres|cuatro|cinco|seis|siete|ocho|diez) personas?)\\b.*");

    /**
     * Dos preguntas puntuales que solo sabe el dueño: el precio de las bebidas (no está en la carta) y
     * para cuántas personas alcanza cada picada. Todo lo demás del menú lo responde el bot.
     */
    static String ownerOnlyQuestion(String normalizedContent) {
        if (normalizedContent == null) return null;
        String n = java.text.Normalizer.normalize(normalizedContent.toLowerCase(), java.text.Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "").replaceAll("[^a-z0-9 ]", " ").replaceAll("\\s+", " ").trim();
        if (PRICE_WORDS.matcher(n).matches() && DRINK_WORDS.matcher(n).matches()) return "PRECIO_BEBIDAS";
        if (PICADA.matcher(n).matches() && PICADA_PORTION.matcher(n).matches()) return "PORCION_PICADA";
        return null;
    }

    /** Preguntas de empleo: las responde el dueño. */
    static boolean isJobInquiry(String normalizedContent) {
        if (normalizedContent == null) return false;
        String n = java.text.Normalizer.normalize(normalizedContent.toLowerCase(), java.text.Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "").replaceAll("[^a-z0-9 ]", " ").replaceAll("\\s+", " ").trim();
        return JOB.matcher(n).matches();
    }

    /** Cortesías y confirmaciones sueltas: no son preguntas, no merecen IA ni pasar al encargado. */
    static boolean isSmallTalk(String text) {
        if (text == null) return false;
        String n = java.text.Normalizer.normalize(text.toLowerCase().trim(), java.text.Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "")
                .replaceAll("[^a-z ]", " ").replaceAll("\\s+", " ").trim();
        if (n.isEmpty()) return true;   // solo emojis o signos ("👍", "🙏")
        return SMALL_TALK.matcher(n).matches();
    }

    private ContactEntity getOrCreateContact(String phone, String displayName) {
        return contactRepository.findByPhone(phone)
                .orElseGet(() -> {
                    log.info("[Pipeline] New contact: {}", phone);
                    return contactRepository.save(ContactEntity.builder()
                            .phone(phone)
                            .displayName(displayName)
                            .lastSeen(LocalDateTime.now())
                            .build());
                });
    }

    private ConversationEntity getOrCreateConversation(ContactEntity contact, boolean[] isNewConversation) {
        return conversationRepository.findByContactIdAndIsDeletedFalse(contact.getId())
                .orElseGet(() -> {
                    log.info("[Pipeline] New conversation for contact: {}", contact.getPhone());
                    isNewConversation[0] = true;
                    return conversationRepository.save(ConversationEntity.builder()
                            .contact(contact)
                            .status(ConversationStatus.AUTO)
                            .lastMessageAt(LocalDateTime.now())
                            .build());
                });
    }

    private MessageEntity persistMessage(ConversationEntity conversation, String waMessageId,
                                          MessageDirection direction, String content,
                                          MessageType type, ProcessedBy processedBy, int tokensUsed) {
        MessageEntity message = MessageEntity.builder()
                .conversation(conversation)
                .waMessageId(waMessageId)
                .direction(direction)
                .content(content)
                .messageType(type)
                .processedBy(processedBy)
                .aiTokensUsed(tokensUsed)
                .sentAt(LocalDateTime.now())
                .build();
        return messageRepository.save(message);
    }

    private record PendingSend(String targetJid, String text, Poll poll, Location location, UUID messageId) {
        PendingSend(String targetJid, String text, Poll poll, Location location) {
            this(targetJid, text, poll, location, null);
        }
    }

    /** Esperas entre reintentos cuando el servicio de WhatsApp no está conectado (≈2 min en total). */
    private static final long[] RETRY_WAITS_MS = {15_000, 30_000, 60_000};

    private record Location(double latitude, double longitude, String name) {}

    /** La ubicación va en la cola de envíos, después del texto, con su propio retraso humano. */
    private void queueLocation(ConversationEntity conversation, String remoteJid, List<PendingSend> pendingSends,
                               double latitude, double longitude, String name) {
        String targetJid = remoteJid != null && !remoteJid.isBlank()
                ? remoteJid
                : conversation.getContact().getPhone() + "@s.whatsapp.net";
        pendingSends.add(new PendingSend(targetJid, null, null, new Location(latitude, longitude, name), null));
    }

    private void sendAndPersistResponse(ConversationEntity conversation, String remoteJid,
                                         String responseText, ProcessedBy processedBy, int tokensUsed,
                                         List<PendingSend> pendingSends) {
        sendAndPersistResponse(conversation, remoteJid, responseText, processedBy, tokensUsed, pendingSends, null);
    }

    private void sendAndPersistResponse(ConversationEntity conversation, String remoteJid,
                                         String responseText, ProcessedBy processedBy, int tokensUsed,
                                         List<PendingSend> pendingSends, Poll poll) {
        // Usar remoteJid (JID completo) para enviar, no solo el phone
        String targetJid = remoteJid != null && !remoteJid.isBlank()
                ? remoteJid
                : conversation.getContact().getPhone() + "@s.whatsapp.net";

        // Persistir respuesta OUTBOUND (dentro de la transacción). Si hay encuesta, se guardan
        // también las opciones para que el dashboard muestre lo mismo que vio el cliente.
        String persistedText = responseText;
        if (poll != null && poll.options() != null && !poll.options().isEmpty()) {
            persistedText = responseText + "\n\n" + poll.options().stream()
                    .map(o -> "• " + o).collect(java.util.stream.Collectors.joining("\n"));
        }
        MessageEntity outbound = persistMessage(conversation, null,
                MessageDirection.OUTBOUND, persistedText, MessageType.TEXT, processedBy, tokensUsed);
        outbound.setStatus("QUEUED");
        messageRepository.save(outbound);

        // Notificar dashboard
        wsPublisher.publishNewMessage(buildMessageEvent(outbound,
                conversation.getContact().getPhone(),
                conversation.getContact().getDisplayName()));

        // Cola para envío FUERA de la transacción (sleep + WhatsApp API)
        pendingSends.add(new PendingSend(targetJid, responseText, poll, null, outbound.getId()));
    }

    private static final java.util.regex.Pattern OFFER_REASON =
            java.util.regex.Pattern.compile("\"reason\"\\s*:\\s*\"([A-Z_]+)\"");

    static String offerReason(String pendingActionData) {
        if (pendingActionData != null) {
            var m = OFFER_REASON.matcher(pendingActionData);
            if (m.find()) return m.group(1);
        }
        return "AI_OFFER_ACCEPTED";
    }

    private Map<String, Object> buildMessageEvent(MessageEntity msg, String phone, String name) {
        return Map.of(
                "type", "NEW_MESSAGE",
                "messageId", msg.getId().toString(),
                "conversationId", msg.getConversation().getId().toString(),
                "phone", phone,
                "displayName", name != null ? name : phone,
                "content", msg.getContent() != null ? msg.getContent() : "",
                "direction", msg.getDirection().name(),
                "processedBy", msg.getProcessedBy() != null ? msg.getProcessedBy().name() : "UNKNOWN",
                "sentAt", msg.getSentAt() != null ? msg.getSentAt().toString() : LocalDateTime.now().toString()
        );
    }

    private Map<String, Object> buildConversationEvent(ConversationEntity conv) {
        return Map.of(
                "type", "CONVERSATION_UPDATE",
                "conversationId", conv.getId().toString(),
                "status", conv.getStatus().name(),
                "unreadCount", conv.getUnreadCount(),
                "lastMessageAt", conv.getLastMessageAt() != null ? conv.getLastMessageAt().toString() : ""
        );
    }

    /**
     * Detecta si el usuario quiere ver la ubicación del restaurante.
     */
    private boolean isLocationRequest(String normalizedContent) {
        if (normalizedContent == null || normalizedContent.isBlank()) return false;
        return normalizedContent.contains("ubicacion") ||
               normalizedContent.contains("ubicación") ||
               normalizedContent.contains("ubican") ||
               normalizedContent.contains("ubicada") ||
               normalizedContent.contains("donde se encuentra") ||
               normalizedContent.contains("donde queda") ||
               normalizedContent.contains("que bus") ||
               normalizedContent.contains("en bus") ||
               normalizedContent.contains("buseta") ||
               normalizedContent.contains("transporte publico") ||
               normalizedContent.contains("transporte público") ||
               normalizedContent.contains("como llegar") ||
               normalizedContent.contains("cómo llegar") ||
               normalizedContent.contains("dónde queda") ||
               normalizedContent.contains("dónde se encuentra") ||
               normalizedContent.contains("dónde están") ||
               normalizedContent.contains("donde estan") ||
               normalizedContent.contains("donde esta") ||
               normalizedContent.contains("dónde está") ||
               normalizedContent.contains("en dónde") ||
               normalizedContent.contains("en donde") ||
               normalizedContent.contains("como llego") ||
               normalizedContent.contains("cómo llego") ||
               normalizedContent.contains("dirección") ||
               normalizedContent.contains("direccion") ||
               normalizedContent.contains("location");
    }

    /**
     * Detecta si el usuario quiere ver el menú/cart del restaurante.
     */
    /** FAQ fuerte (no la genérica de "precios del menú") para una pregunta que nombra el menú/los platos. */
    private java.util.Optional<String> specificMenuFaq(String content) {
        return faqMatchingService.findMatch(content,
                f -> f.getQuestion() != null && f.getQuestion().startsWith("¿Cuánto valen los platos"), 3);
    }

    private static final java.util.regex.Pattern PRICE_LIST = java.util.regex.Pattern.compile(
            ".*\\b(precios|lista de precios|cuanto valen los platos|cuanto cuestan los platos|cuanto cuesta la comida|"
            + "cuanto vale la comida|cuanto vale comer|cuanto cuesta comer|valores de los platos|que precios manejan|"
            + "que precios tienen|precio de los platos|precio de la comida|que tan caro)\\b.*");

    /** "¿Qué precios manejan?", "¿cuánto vale la comida?": se manda el menú con los precios. */
    static boolean isPriceListRequest(String normalizedContent) {
        if (normalizedContent == null) return false;
        String n = java.text.Normalizer.normalize(normalizedContent.toLowerCase(), java.text.Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "").replaceAll("[^a-z0-9 ]", " ").replaceAll("\\s+", " ").trim();
        return PRICE_LIST.matcher(n).matches();
    }

    private boolean isMenuRequest(String normalizedContent) {
        if (normalizedContent == null || normalizedContent.isBlank()) return false;
        return normalizedContent.contains("menu") ||
               normalizedContent.contains("menú") ||
               normalizedContent.contains("carta") ||
               normalizedContent.contains("platos") ||
               normalizedContent.contains("qué tienen") ||
               normalizedContent.contains("que tienen") ||
               normalizedContent.contains("qué sirven") ||
               normalizedContent.contains("que sirven") ||
               normalizedContent.contains("qué venden") ||
               normalizedContent.contains("que venden") ||
               normalizedContent.contains("envíame el menú") ||
               normalizedContent.contains("enviame el menu") ||
               normalizedContent.contains("pasame el menú") ||
               normalizedContent.contains("pasame el menu");
    }

    /**
     * Envía el PDF del menú al usuario.
     * El PDF está en static resources: /menu-bendito-chicharron.pdf
     */
    private void sendMenuPdf(ConversationEntity conversation, String remoteJid, List<PendingSend> pendingSends,
                             String introMessage) {
        String targetJid = remoteJid != null && !remoteJid.isBlank()
                ? remoteJid
                : conversation.getContact().getPhone() + "@s.whatsapp.net";

        // Texto introductorio antes del PDF
        sendAndPersistResponse(conversation, remoteJid, introMessage, ProcessedBy.SYSTEM, 0, pendingSends);

        // Ruta local del PDF dentro del container whatsapp-service
        String pdfPath = "/app/public/menu-bendito-chicharron.pdf";

        try {
            whatsAppClient.sendDocument(targetJid, pdfPath, "Menu-Bendito-Chicharron.pdf", "application/pdf");
            log.info("[Pipeline] Menu PDF sent to {}", targetJid);
        } catch (Exception e) {
            log.error("[Pipeline] Failed to send menu PDF to {}: {}", targetJid, e.getMessage());
            // Fallback: enviar mensaje de texto indicando que hay menú
            String fallbackMsg = "Disculpa, no pude enviar el menú en este momento. " +
                    "¿Puedes preguntar por horarios, precios o reservaciones? 😊";
            sendAndPersistResponse(conversation, remoteJid, fallbackMsg, ProcessedBy.SYSTEM, 0, pendingSends);
        }
    }

    /**
     * Responde una pregunta del usuario durante el flujo de reserva.
     * Usa FAQ matching y AI como fallback, sin interrumpir el flujo de reserva.
     *
     * @param conversation la conversación activa
     * @param question la pregunta del usuario
     * @param remoteJid el JID de WhatsApp
     * @return la respuesta a la pregunta
     */
    private String answerQuestionDuringReservation(ConversationEntity conversation, String question, String remoteJid) {
        log.info("[Pipeline] Answering question during reservation flow: {}", question);

        var opening = OpeningHours.answer(question, LocalDateTime.now(java.time.ZoneId.of("America/Bogota")));
        if (opening.isPresent()) return opening.get();

        // Intentar FAQ matching primero
        var faqMatch = faqMatchingService.findMatch(question);
        if (faqMatch.isPresent()) {
            log.info("[Pipeline] FAQ match during reservation: {}", faqMatch.get());
            return faqMatch.get();
        }

        // Intentar keyword matching
        var keywordMatch = keywordMatchingService.findMatch(question);
        if (keywordMatch.isPresent()) {
            log.info("[Pipeline] Keyword match during reservation: {}", keywordMatch.get());
            return keywordMatch.get();
        }

        // Fallback a AI
        try {
            var aiResult = aiService.generateResponse(conversation.getId(), question);
            if (aiResult != null && !aiResult.needsOwner()) {
                log.info("[Pipeline] AI response during reservation (tokens: {})", aiResult.getTokensUsed());
                return aiResult.getText();
            }
        } catch (Exception e) {
            log.error("[Pipeline] AI error during reservation question: {}", e.getMessage());
        }

        // Ni FAQ ni IA: la contesta el encargado (el que llama hace la transferencia)
        return null;
    }

    /**
     * Combina la respuesta del motor de reservas con la FAQ de la pregunta lateral del mensaje.
     * Ej.: "reserva para 10 y voy con mi perro" → FAQ de mascotas + "Para cuántas personas…".
     */
    private String withSideFaqAnswer(String content, String engineText) {
        // La restricción del VIP ya explica la excepción; anteponer la FAQ general de mascotas confunde.
        if (engineText.contains("VIP no manejamos")) return engineText;
        // La encuesta de celebración ya trae el precio del paquete: anteponer la FAQ de decoración
        // repetía la misma cifra dos veces ("$40.000..." + "el paquete incluye...").
        // Se cubren todas las preguntas de la encuesta (motivo, género, decoración y homenajeados).
        if (engineText.contains("homenajeados") || engineText.contains("motivo de la reserva")
                || engineText.contains("cumpleaños es de") || engineText.contains("decoración y postre")) {
            return engineText;
        }
        // Respuesta a la encuesta ("2 homenajeados", "3 homenajeados"): NO es una pregunta lateral.
        // Antes la FAQ "¿Qué incluye la celebración?" matcheaba la palabra "homenajeados" y se colaba
        // justo cuando el cliente ya había respondido todo.
        if (content != null && TextNormalizer.normalize(content).contains("homenajeado")) {
            return engineText;
        }
        var sideFaq = faqMatchingService.findMatch(content, MessageProcessingService::isReservationFaq, 3);
        if (sideFaq.isEmpty()) {
            return engineText;
        }
        log.info("[Pipeline] Side FAQ while answering reservation: {}", sideFaq.get());
        return sideFaq.get() + "\n\n" + engineText;
    }

    /** FAQs que pertenecen al dominio de reservas: el motor ya responde esas, no se anteponen. */
    private static boolean isReservationFaq(FaqItemEntity faq) {
        String question = faq.getQuestion().toLowerCase(Locale.ROOT);
        if (question.contains("reserv") || question.contains("apartar") || question.contains("agendar")
                || question.contains("horario") || question.contains("abren") || question.contains("cierran")) {
            return true;
        }
        String[] keywords = faq.getKeywords();
        if (keywords == null) return false;
        for (String keyword : keywords) {
            String k = keyword.toLowerCase(Locale.ROOT);
            if (k.contains("reserv") || k.contains("apart") || k.contains("agend")
                    || k.equals("mesa") || k.equals("mesas") || k.equals("cita")
                    || k.contains("disponibilidad") || k.contains("cupo")
                    || k.equals("horario") || k.contains("abren") || k.contains("cierran")
                    || k.contains("atienden")) {
                return true;
            }
        }
        return false;
    }

    /** ¿El primer mensaje es una pregunta? Si lo es, se contesta (FAQ/IA) en vez de mandar la bienvenida. */
    private static boolean looksLikeQuestion(String content) {
        if (content.contains("?")) return true;
        String n = TextNormalizer.normalize(content);
        if (n.isEmpty()) return false;
        String first = n.split(" ")[0];
        return QUESTION_OPENERS.contains(first) || n.startsWith("hay ") || n.startsWith("se puede ")
                || n.startsWith("me dan ") || n.startsWith("nos dan ");
    }

    /** Saludo simple: no merece repetir ubicación ni la bienvenida completa. */
    private static boolean isGreeting(String n) {
        if (n == null) return false;
        String t = n.trim();
        return t.equals("hola") || t.equals("holaa") || t.equals("buenas") || t.equals("buenos dias")
                || t.equals("buenas tardes") || t.equals("buenas noches") || t.startsWith("hola ")
                || t.startsWith("buenas ");
    }
}

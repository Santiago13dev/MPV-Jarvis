package com.whatsappmvp.application.owner;

import com.whatsappmvp.config.AppProperties;
import com.whatsappmvp.domain.enums.ConversationStatus;
import com.whatsappmvp.domain.enums.MessageDirection;
import com.whatsappmvp.domain.enums.MessageType;
import com.whatsappmvp.domain.enums.ProcessedBy;
import com.whatsappmvp.infrastructure.client.WhatsAppServiceClient;
import com.whatsappmvp.infrastructure.persistence.entity.BusinessConfigEntity;
import com.whatsappmvp.infrastructure.persistence.entity.ConversationEntity;
import com.whatsappmvp.infrastructure.persistence.entity.MessageEntity;
import com.whatsappmvp.infrastructure.persistence.jpa.BusinessConfigJpaRepository;
import com.whatsappmvp.infrastructure.persistence.jpa.ConversationJpaRepository;
import com.whatsappmvp.infrastructure.persistence.jpa.MessageJpaRepository;
import com.whatsappmvp.infrastructure.websocket.WebSocketEventPublisher;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * El dueño atiende por WhatsApp, sin el panel web.
 *
 * <ul>
 *   <li>Al transferir un cliente, el dueño recibe un aviso con un número de chat ("Chat #12"), el motivo y
 *       los últimos mensajes.</li>
 *   <li>Lo que el dueño le escribe al bot se reenvía al cliente desde el WhatsApp del restaurante:
 *       al chat activo, al chat del aviso que está respondiendo (deslizar → responder) o a "#12 texto".</li>
 *   <li>Lo que el cliente sigue escribiendo mientras lo atiende el dueño le llega al dueño.</li>
 *   <li>Comandos: #fin, #chats, #hoy, #mañana, #ayuda.</li>
 * </ul>
 *
 * El dueño se reconoce por el "teléfono del administrador" del panel (business_config.admin_phone).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OwnerRelayService {

    private static final int MAX_LIST = 10;

    private final BusinessConfigJpaRepository configRepository;
    private final ConversationJpaRepository conversationRepository;
    private final MessageJpaRepository messageRepository;
    private final WhatsAppServiceClient whatsAppClient;
    private final WebSocketEventPublisher wsPublisher;
    private final OwnerDigestService digest;
    private final AppProperties props;
    private final TransactionTemplate transactionTemplate;
    private final Clock clock;
    private final com.whatsappmvp.application.service.ReservationService reservationService;
    private final com.whatsappmvp.infrastructure.persistence.jpa.ReservationJpaRepository reservationRepository;
    private final com.whatsappmvp.application.service.PushNotificationService pushNotificationService;
    private final com.whatsappmvp.infrastructure.persistence.jpa.FaqJpaRepository faqRepository;

    /** WhatsApp puede reenviar el mismo mensaje al reconectar: los del dueño no se guardan, así que se recuerdan aquí. */
    private final Set<String> seenOwnerMessages = Collections.newSetFromMap(Collections.synchronizedMap(
            new LinkedHashMap<String, Boolean>(64, 0.75f, false) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Boolean> eldest) {
                    return size() > 500;
                }
            }));

    // ── Identificar al dueño ─────────────────────────────────────────────────

    public Optional<String> ownerPhone() {
        String configured = configRepository.findFirstByOrderByCreatedAtAsc()
                .map(BusinessConfigEntity::getAdminPhone)
                .filter(p -> OwnerText.digits(p).length() >= 10)
                .orElse(null);
        if (configured != null) return Optional.of(configured);
        String fromEnv = props.getAdmin() != null ? props.getAdmin().getPhone() : null;
        return OwnerText.digits(fromEnv).length() >= 10 ? Optional.of(fromEnv) : Optional.empty();
    }

    public Optional<String> ownerJid() {
        return ownerPhone().map(OwnerText::toJid);
    }

    /** ¿El mensaje viene del celular del dueño? Usa el número real cuando WhatsApp lo oculta (@lid). */
    public boolean isOwner(String phone, String senderPhone) {
        Optional<String> owner = ownerPhone();
        if (owner.isEmpty()) return false;
        return OwnerText.sameNumber(owner.get(), phone) || OwnerText.sameNumber(owner.get(), senderPhone);
    }

    // ── Avisos al dueño (los llaman otros servicios) ─────────────────────────

    /**
     * Aviso de transferencia. Se llama dentro de la transacción que pasa el chat a HUMAN_TAKEOVER:
     * asigna el número de chat y, si el dueño no está atendiendo otro, lo deja como chat activo.
     * El WhatsApp sale después del commit.
     */
    public void notifyTransfer(ConversationEntity conversation, String reasonLabel, String lastMessage) {
        try {
            pushNotificationService.notifyHandoff(conversation, customerName(conversation), reasonLabel);
        } catch (Exception e) {
            log.debug("[Owner] Push de transferencia omitido: {}", e.getMessage());
        }
        Optional<String> owner = ownerPhone();
        if (owner.isEmpty()) {
            log.warn("[Owner] Sin teléfono del dueño configurado — aviso de transferencia omitido");
            return;
        }
        int number = ensureHandoffNumber(conversation);
        boolean madeActive = activateIfFree(conversation);

        StringBuilder sb = new StringBuilder("🙋 *Cliente necesita atención* — Chat #").append(number).append("\n\n")
                .append("👤 ").append(customerName(conversation)).append(" · ")
                .append(OwnerText.prettyPhone(conversation.getContact().getPhone())).append("\n")
                .append("❓ ").append(reasonLabel).append("\n");

        List<MessageEntity> recent = recentMessages(conversation.getId(), 5);
        if (!recent.isEmpty()) {
            sb.append("\n💬 Últimos mensajes:\n");
            for (MessageEntity m : recent) {
                sb.append(m.getDirection() == MessageDirection.INBOUND ? "• Cliente: " : "• Bot: ")
                        .append(OwnerText.shorten(m.getContent() != null ? m.getContent() : "[" + m.getMessageType() + "]", 140))
                        .append("\n");
            }
        } else if (lastMessage != null && !lastMessage.isBlank()) {
            sb.append("\n💬 \"").append(OwnerText.shorten(lastMessage, 200)).append("\"\n");
        }

        sb.append("\n");
        if (madeActive) {
            sb.append("✍️ *Escríbeme aquí tu respuesta* y se la envío desde el WhatsApp del restaurante.\n");
        } else {
            sb.append("✍️ Para responderle, *desliza este mensaje y responde*, o escribe *#").append(number)
                    .append(" tu mensaje*. (Sigues atendiendo otro chat.)\n");
        }
        sb.append("Cuando termines escribe *#fin* y el bot vuelve a atenderlo.");
        if (reasonLabel != null && reasonLabel.contains("no sabe responder")) {
            sb.append("\n\n💡 Después de responderle escribe *#guardar*: el bot aprende tu respuesta "
                    + "y la próxima vez la contesta solo.");
        }
        sendToOwnerAfterCommit(sb.toString());
    }

    /** Lo que escribe un cliente que está siendo atendido por el dueño. */
    public void forwardCustomerMessage(ConversationEntity conversation, String content, MessageType type) {
        if (ownerPhone().isEmpty()) return;
        int number = ensureHandoffNumber(conversation);
        String body = content != null && !content.isBlank()
                ? content
                : "[" + (type != null ? typeLabel(type) : "mensaje") + " — míralo en el panel]";
        sendToOwnerAfterCommit("💬 *" + customerName(conversation) + "* (Chat #" + number + "):\n" + body);
    }

    /** Mensaje libre al dueño (copias de reservas, resumen diario...). No hace nada si no hay dueño configurado. */
    public boolean sendToOwner(String text) {
        Optional<String> owner = ownerPhone();
        if (owner.isEmpty()) return false;
        try {
            whatsAppClient.sendText(OwnerText.toJid(owner.get()), text);
            return true;
        } catch (Exception e) {
            log.error("[Owner] No se pudo enviar al dueño: {}", e.getMessage());
            return false;
        }
    }

    // ── Mensajes que escribe el dueño ────────────────────────────────────────

    public void handleOwnerMessage(String ownerJid, String content, String quotedText, String waMessageId,
                                   MessageType type) {
        if (waMessageId != null && !seenOwnerMessages.add(waMessageId)) {
            log.info("[Owner] Mensaje repetido {} — ignorado", waMessageId);
            return;
        }
        String replyJid = ownerJid != null && !ownerJid.isBlank()
                ? ownerJid : ownerPhone().map(OwnerText::toJid).orElse(null);
        if (replyJid == null) return;

        List<Outgoing> out = new ArrayList<>();
        String cmd = content != null && content.trim().startsWith("#") ? OwnerText.commandWord(content) : "";
        if (cmd.equals("aprobar") || cmd.equals("confirmar") || cmd.equals("rechazar")) {
            // Fuera de la transacción del relevo: si el pago no se puede aprobar, ReservationService lanza una
            // excepción que dejaría la transacción exterior marcada para rollback.
            out.add(Outgoing.toOwner(replyJid, payment(cmd, OwnerText.commandArg(content))));
            for (Outgoing o : out) send(o, replyJid);
            return;
        }
        try {
            transactionTemplate.executeWithoutResult(s -> decide(content, quotedText, type, replyJid, out));
        } catch (Exception e) {
            log.error("[Owner] Error procesando mensaje del dueño: {}", e.getMessage(), e);
            out.clear();
            out.add(Outgoing.toOwner(replyJid, "⚠️ No pude procesar tu mensaje. Intenta de nuevo en un momento."));
        }
        for (Outgoing o : out) send(o, replyJid);
    }

    private void decide(String content, String quotedText, MessageType type, String ownerJid, List<Outgoing> out) {
        String text = content != null ? content.trim() : "";

        if (text.isEmpty()) {
            if (type != null && type != MessageType.TEXT && type != MessageType.UNKNOWN) {
                out.add(Outgoing.toOwner(ownerJid, "Por ahora solo puedo reenviarle *texto* al cliente. "
                        + "Escríbele lo que necesites decirle. 🙏"));
            }
            return;
        }

        if (text.startsWith("#")) {
            Optional<OwnerText.Numbered> numbered = OwnerText.numbered(text);
            if (numbered.isPresent()) {
                selectOrSend(numbered.get().number(), numbered.get().text(), ownerJid, out);
                return;
            }
            String cmd = OwnerText.commandWord(text);
            String arg = OwnerText.commandArg(text);
            switch (cmd) {
                case "fin", "bot", "listo", "terminar" -> finish(arg, ownerJid, out);
                case "chats", "chat", "pendientes" -> out.add(Outgoing.toOwner(ownerJid, chatList()));
                case "hoy" -> out.add(Outgoing.toOwner(ownerJid, digest.dayReport(today(), "Reservas de hoy")));
                case "manana" -> out.add(Outgoing.toOwner(ownerJid,
                        digest.dayReport(today().plusDays(1), "Reservas de mañana")));
                case "semana" -> {
                    // Semana en curso hasta hoy (lunes → hoy)
                    LocalDate monday = today().with(java.time.temporal.TemporalAdjusters.previousOrSame(java.time.DayOfWeek.MONDAY));
                    out.add(Outgoing.toOwner(ownerJid, digest.weeklyReport(monday, today())));
                }
                case "guardar", "aprender", "aprende" -> out.add(Outgoing.toOwner(ownerJid, saveAsFaq(arg)));
                default -> out.add(Outgoing.toOwner(ownerJid, help()));
            }
            return;
        }

        // Texto normal: va al chat del aviso que está respondiendo o, si no, al chat activo
        Optional<Integer> quoted = OwnerText.chatRef(quotedText);
        if (quoted.isPresent()) {
            selectOrSend(quoted.get(), text, ownerJid, out);
            return;
        }
        Optional<ConversationEntity> active = activeConversation();
        if (active.isEmpty()) {
            out.add(Outgoing.toOwner(ownerJid, "No tienes ningún chat abierto con un cliente.\n\n" + help()));
            return;
        }
        relay(active.get(), text, false, ownerJid, out);
    }

    private void selectOrSend(int number, String text, String ownerJid, List<Outgoing> out) {
        Optional<ConversationEntity> conv = conversationRepository.findByHandoffNumber(number);
        if (conv.isEmpty()) {
            out.add(Outgoing.toOwner(ownerJid, "No encuentro el Chat #" + number + ". Escribe *#chats* para ver los abiertos."));
            return;
        }
        ConversationEntity c = conv.get();
        boolean changed = setActive(c);
        if (text == null) {
            out.add(Outgoing.toOwner(ownerJid, "👉 Ahora le respondes a *" + customerName(c) + "* (Chat #" + number + ").\n\n"
                    + recentAsText(c) + "\nEscribe tu mensaje y se lo envío."));
            return;
        }
        relay(c, text, changed, ownerJid, out);
    }

    /** Guarda el mensaje del dueño en el chat del cliente y lo deja listo para enviar. */
    private void relay(ConversationEntity c, String text, boolean confirmTarget, String ownerJid, List<Outgoing> out) {
        boolean wasBot = c.getStatus() != ConversationStatus.HUMAN_TAKEOVER;
        int number = ensureHandoffNumber(c);
        c.setStatus(ConversationStatus.HUMAN_TAKEOVER);
        c.setPendingAction(null);
        c.setUnreadCount(0);
        c.setLastMessageAt(LocalDateTime.now(clock));
        conversationRepository.save(c);
        setActive(c);

        MessageEntity msg = messageRepository.save(MessageEntity.builder()
                .conversation(c)
                .direction(MessageDirection.OUTBOUND)
                .content(text)
                .messageType(MessageType.TEXT)
                .processedBy(ProcessedBy.HUMAN)
                .status("SENT")
                .build());

        wsPublisher.publishNewMessage(Map.of(
                "type", "NEW_MESSAGE",
                "messageId", msg.getId().toString(),
                "conversationId", c.getId().toString(),
                "phone", c.getContact().getPhone(),
                "displayName", customerName(c),
                "content", text,
                "direction", MessageDirection.OUTBOUND.name(),
                "processedBy", ProcessedBy.HUMAN.name(),
                "sentAt", LocalDateTime.now(clock).toString()));
        publishConversation(c);

        out.add(Outgoing.toCustomer(customerJid(c), text, msg.getId(), number, customerName(c)));
        if (wasBot) {
            out.add(Outgoing.toOwner(ownerJid, "✅ Enviado a *" + customerName(c) + "* (Chat #" + number
                    + "). El bot deja de responderle hasta que escribas *#fin*."));
        } else if (confirmTarget) {
            out.add(Outgoing.toOwner(ownerJid, "✅ Enviado a *" + customerName(c) + "* (Chat #" + number + ")."));
        }
    }

    private void finish(String arg, String ownerJid, List<Outgoing> out) {
        Optional<ConversationEntity> target;
        String digits = OwnerText.digits(arg);
        if (!digits.isEmpty()) {
            target = conversationRepository.findByHandoffNumber(Integer.parseInt(digits.length() > 6 ? digits.substring(0, 6) : digits));
        } else {
            target = activeConversation();
        }
        if (target.isEmpty()) {
            out.add(Outgoing.toOwner(ownerJid, "No hay un chat para cerrar. Escribe *#chats* para ver los abiertos."));
            return;
        }
        ConversationEntity c = target.get();
        c.setStatus(ConversationStatus.AUTO);
        c.setPendingAction(null);
        c.setUnreadCount(0);
        conversationRepository.save(c);
        publishConversation(c);

        configRepository.findFirstByOrderByCreatedAtAsc().ifPresent(cfg -> {
            if (c.getId().equals(cfg.getOwnerActiveConversationId())) {
                cfg.setOwnerActiveConversationId(null);
                configRepository.save(cfg);
            }
        });

        long stillOpen = conversationRepository.countByStatus(ConversationStatus.HUMAN_TAKEOVER);
        String tail = stillOpen > 0
                ? "\n\nTe quedan " + stillOpen + (stillOpen == 1 ? " chat abierto" : " chats abiertos") + ". Escribe *#chats* para verlos."
                : "";
        out.add(Outgoing.toOwner(ownerJid, "🤖 Listo. El bot vuelve a atender a *" + customerName(c)
                + "* (Chat #" + ensureHandoffNumber(c) + ")." + tail));
    }

    /**
     * #guardar [N]: la última pregunta del cliente y la última respuesta del dueño en ese chat se guardan como
     * "Respuesta del bot" (FAQ). La próxima vez que alguien pregunte lo mismo, el bot contesta solo.
     */
    private String saveAsFaq(String arg) {
        String digits = OwnerText.digits(arg);
        Optional<ConversationEntity> target = !digits.isEmpty()
                ? conversationRepository.findByHandoffNumber(Integer.parseInt(digits.length() > 6 ? digits.substring(0, 6) : digits))
                : activeConversation();
        if (target.isEmpty()) {
            return "¿De cuál chat? Escribe *#guardar* y el número, por ejemplo *#guardar 12*.";
        }
        List<MessageEntity> recent = recentMessages(target.get().getId(), 20);
        String answer = null;
        String question = null;
        for (int i = recent.size() - 1; i >= 0; i--) {
            MessageEntity m = recent.get(i);
            if (answer == null) {
                if (m.getDirection() == MessageDirection.OUTBOUND && m.getProcessedBy() == ProcessedBy.HUMAN
                        && m.getContent() != null && !m.getContent().isBlank()) {
                    answer = m.getContent().trim();
                }
            } else if (m.getDirection() == MessageDirection.INBOUND && m.getContent() != null
                    && m.getContent().trim().length() >= 6) {
                question = m.getContent().replaceFirst("^🎤\\s*", "").trim();
                break;
            }
        }
        if (answer == null || question == null) {
            return "Primero respóndele al cliente y luego escribe *#guardar*. Así guardo su pregunta con tu respuesta.";
        }
        List<String> keywords = com.whatsappmvp.application.service.FaqMatchingService.keywordsFrom(question);
        if (keywords.isEmpty()) {
            return "No pude sacar palabras clave de \"" + OwnerText.shorten(question, 80)
                    + "\". Agrégala desde el panel → Ajustes → Respuestas del bot.";
        }
        String q = question.length() > 180 ? question.substring(0, 177) + "…" : question;
        faqRepository.save(com.whatsappmvp.infrastructure.persistence.entity.FaqItemEntity.builder()
                .question(q).answer(answer).keywords(keywords.toArray(String[]::new))
                .priority(50).isActive(true).build());
        log.info("[Owner] FAQ guardada desde WhatsApp: '{}' ({})", q, keywords);
        return "✅ *Aprendido.* Cuando alguien pregunte algo como:\n\"" + OwnerText.shorten(q, 120)
                + "\"\nel bot responderá:\n\"" + OwnerText.shorten(answer, 200) + "\"\n\n"
                + "Palabras clave: " + String.join(", ", keywords)
                + ".\nPuedes cambiarla en el panel → Ajustes → Respuestas del bot.";
    }

    /** #aprobar 104 · #rechazar 104 motivo: el aviso al cliente sale solo (ReservationNotificationService). */
    private String payment(String cmd, String arg) {
        String[] parts = arg.trim().split("\\s+", 2);
        String number = OwnerText.digits(parts[0]);
        if (number.isEmpty()) {
            return "Escribe el número de la reserva. Ejemplo: *#" + (cmd.equals("rechazar") ? "rechazar 104 no llegó el dinero" : "aprobar 104") + "*";
        }
        var found = reservationRepository.findByReservationNumber(Long.parseLong(number.length() > 12 ? number.substring(0, 12) : number));
        if (found.isEmpty()) return "No encuentro la reserva #" + number + ".";
        var actor = com.whatsappmvp.application.reservation.Actor.admin("dueño (WhatsApp)");
        try {
            if (cmd.equals("rechazar")) {
                String note = parts.length > 1 ? parts[1] : null;
                reservationService.rejectReceipt(found.get().getId(), actor, note);
                return "↩️ Comprobante de la reserva #" + number + " rechazado. Le pedí al cliente que lo envíe de nuevo"
                        + (note != null ? " (motivo: " + note + ")." : ".");
            }
            var r = reservationService.confirm(found.get().getId(), actor);
            return "✅ Reserva #" + number + " de *" + r.getCustomerName() + "* confirmada. Ya le avisé al cliente.";
        } catch (Exception e) {
            log.info("[Owner] {} #{} no aplicó: {}", cmd, number, e.getMessage());
            return "No pude " + (cmd.equals("rechazar") ? "rechazar" : "aprobar") + " la reserva #" + number + ": "
                    + e.getMessage();
        }
    }

    private String chatList() {
        var open = conversationRepository.findByStatusOrderByLastMessageAtDesc(
                ConversationStatus.HUMAN_TAKEOVER, PageRequest.of(0, MAX_LIST)).getContent();
        if (open.isEmpty()) return "✅ No hay clientes esperando. El bot está atendiendo todos los chats.";
        UUID active = configRepository.findFirstByOrderByCreatedAtAsc()
                .map(BusinessConfigEntity::getOwnerActiveConversationId).orElse(null);
        StringBuilder sb = new StringBuilder("🙋 *Chats que atiendes tú:*\n\n");
        for (ConversationEntity c : open) {
            int n = ensureHandoffNumber(c);
            sb.append(c.getId().equals(active) ? "👉 " : "• ").append("*#").append(n).append("* ")
                    .append(customerName(c));
            if (c.getLastMessageAt() != null) sb.append(" — ").append(ago(c.getLastMessageAt()));
            recentMessages(c.getId(), 1).stream().findFirst().ifPresent(m ->
                    sb.append("\n   ").append(m.getDirection() == MessageDirection.INBOUND ? "Cliente: " : "Tú/bot: ")
                            .append(OwnerText.shorten(m.getContent(), 80)));
            sb.append("\n");
        }
        sb.append("\nEscribe *#número* para elegir a quién responder, o *#fin número* para devolvérselo al bot.");
        return sb.toString();
    }

    private String help() {
        return """
                🤖 *Así me usas desde tu WhatsApp:*

                • Escribe normal → se lo envío al cliente que estás atendiendo.
                • Desliza un aviso y responde → va a ese cliente.
                • *#12 hola* → le escribe al Chat #12.
                • *#fin* → el bot vuelve a atender al cliente.
                • *#chats* → clientes que esperan respuesta tuya.
                • *#hoy* / *#mañana* → reservas del día.
                • *#semana* → resumen de la semana (reservas, reseñas, preguntas nuevas).
                • *#guardar* → el bot aprende tu última respuesta para contestarla solo.
                • *#aprobar 104* → confirma el pago de la reserva #104.
                • *#rechazar 104 motivo* → pide otro comprobante.
                • *#ayuda* → este mensaje.""";
    }

    // ── Envío ────────────────────────────────────────────────────────────────

    private void send(Outgoing o, String ownerJid) {
        try {
            whatsAppClient.sendText(o.jid(), o.text());
        } catch (Exception e) {
            log.error("[Owner] Envío fallido a {}: {}", o.jid(), e.getMessage());
            if (o.messageId() != null) {
                try {
                    messageRepository.findById(o.messageId()).ifPresent(m -> {
                        m.setStatus("FAILED");
                        messageRepository.save(m);
                    });
                } catch (Exception ignored) {
                    // no bloquea el aviso al dueño
                }
                try {
                    whatsAppClient.sendText(ownerJid, "❌ No pude enviarle tu mensaje a *" + o.customerName()
                            + "* (Chat #" + o.chatNumber() + "). WhatsApp del restaurante puede estar desconectado; "
                            + "intenta de nuevo en unos minutos.");
                } catch (Exception ignored) {
                    // si tampoco sale al dueño, queda en el log y el mensaje en FAILED en el panel
                }
            }
        }
    }

    /** Aviso al dueño que sale después del commit de la transacción actual (o ya, si no hay una). */
    public void notifyOwner(String text) {
        sendToOwnerAfterCommit(text);
    }

    private void sendToOwnerAfterCommit(String text) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    sendToOwner(text);
                }
            });
        } else {
            sendToOwner(text);
        }
    }

    // ── Estado ───────────────────────────────────────────────────────────────

    private int ensureHandoffNumber(ConversationEntity c) {
        if (c.getHandoffNumber() == null) {
            c.setHandoffNumber(conversationRepository.nextHandoffNumber().intValue());
            conversationRepository.save(c);
        }
        return c.getHandoffNumber();
    }

    private Optional<ConversationEntity> activeConversation() {
        return configRepository.findFirstByOrderByCreatedAtAsc()
                .map(BusinessConfigEntity::getOwnerActiveConversationId)
                .flatMap(conversationRepository::findWithContactById)
                .filter(c -> !Boolean.TRUE.equals(c.getIsDeleted()));
    }

    /** Deja este chat como activo. Devuelve true si cambió. */
    private boolean setActive(ConversationEntity c) {
        return configRepository.findFirstByOrderByCreatedAtAsc().map(cfg -> {
            if (c.getId().equals(cfg.getOwnerActiveConversationId())) return false;
            cfg.setOwnerActiveConversationId(c.getId());
            configRepository.save(cfg);
            return true;
        }).orElse(false);
    }

    /** Solo cambia el chat activo si el dueño no está atendiendo otro: así no se le cruzan las respuestas. */
    private boolean activateIfFree(ConversationEntity c) {
        Optional<ConversationEntity> active = activeConversation();
        boolean free = active.isEmpty()
                || active.get().getId().equals(c.getId())
                || active.get().getStatus() != ConversationStatus.HUMAN_TAKEOVER;
        if (free) setActive(c);
        return free;
    }

    // ── Textos ───────────────────────────────────────────────────────────────

    private List<MessageEntity> recentMessages(UUID conversationId, int n) {
        List<MessageEntity> list = new ArrayList<>(messageRepository.findRecent(conversationId, PageRequest.of(0, n)));
        Collections.reverse(list);
        return list;
    }

    private String recentAsText(ConversationEntity c) {
        StringBuilder sb = new StringBuilder();
        for (MessageEntity m : recentMessages(c.getId(), 4)) {
            sb.append(m.getDirection() == MessageDirection.INBOUND ? "• Cliente: " : "• Restaurante: ")
                    .append(OwnerText.shorten(m.getContent(), 120)).append("\n");
        }
        return sb.toString();
    }

    private String customerName(ConversationEntity c) {
        String name = c.getContact().getDisplayName();
        return name != null && !name.isBlank() ? name.trim() : OwnerText.prettyPhone(c.getContact().getPhone());
    }

    private String customerJid(ConversationEntity c) {
        return c.getRemoteJid() != null && !c.getRemoteJid().isBlank()
                ? c.getRemoteJid() : OwnerText.toJid(c.getContact().getPhone());
    }

    private void publishConversation(ConversationEntity c) {
        wsPublisher.publishConversationUpdate(Map.of(
                "type", "CONVERSATION_UPDATE",
                "conversationId", c.getId().toString(),
                "status", c.getStatus().name(),
                "unreadCount", c.getUnreadCount() != null ? c.getUnreadCount() : 0,
                "lastMessageAt", c.getLastMessageAt() != null ? c.getLastMessageAt().toString() : ""));
    }

    private String ago(LocalDateTime t) {
        long min = Math.max(0, Duration.between(t, LocalDateTime.now(clock)).toMinutes());
        if (min < 1) return "ahora";
        if (min < 60) return "hace " + min + " min";
        long h = min / 60;
        return h < 24 ? "hace " + h + " h" : "hace " + (h / 24) + " días";
    }

    private static String typeLabel(MessageType t) {
        return switch (t) {
            case IMAGE -> "foto";
            case AUDIO -> "nota de voz";
            case VIDEO -> "video";
            case DOCUMENT -> "documento";
            case LOCATION -> "ubicación";
            case STICKER -> "sticker";
            default -> "mensaje";
        };
    }

    private LocalDate today() {
        return LocalDate.now(clock);
    }

    /** Un envío pendiente: al dueño (sin messageId) o al cliente (con el mensaje guardado). */
    record Outgoing(String jid, String text, UUID messageId, Integer chatNumber, String customerName) {
        static Outgoing toOwner(String jid, String text) {
            return new Outgoing(jid, text, null, null, null);
        }

        static Outgoing toCustomer(String jid, String text, UUID messageId, int chatNumber, String customerName) {
            return new Outgoing(jid, text, messageId, chatNumber, customerName);
        }
    }
}

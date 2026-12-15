package com.whatsappmvp.adapter.in.web;

import com.whatsappmvp.adapter.dto.request.WebhookMessageRequest;
import com.whatsappmvp.adapter.dto.response.ApiResponse;
import com.whatsappmvp.application.service.MessageProcessingService;
import com.whatsappmvp.application.service.PushNotificationService;
import com.whatsappmvp.config.AppProperties;
import com.whatsappmvp.domain.enums.MessageType;
import com.whatsappmvp.infrastructure.persistence.jpa.WhatsappSessionJpaRepository;
import com.whatsappmvp.infrastructure.websocket.WebSocketEventPublisher;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDateTime;
import java.util.Map;

@Slf4j
@RestController
@RequestMapping("/api/webhook")
@RequiredArgsConstructor
public class WebhookController {

    private final MessageProcessingService messageProcessingService;
    private final com.whatsappmvp.application.service.PerContactTaskQueue taskQueue;
    private final com.whatsappmvp.application.owner.OwnerRelayService ownerRelay;
    private final WhatsappSessionJpaRepository sessionRepository;
    private final WebSocketEventPublisher wsPublisher;
    private final PushNotificationService pushNotificationService;
    private final AppProperties props;

    @PostMapping("/message")
    public ResponseEntity<Void> receiveMessage(
            @RequestHeader(value = "X-Webhook-Secret", required = false) String secret,
            @RequestBody WebhookMessageRequest req) {

        if (!props.getWhatsapp().getWebhookSecret().equals(secret)) {
            log.warn("[Webhook] Invalid secret");
            return ResponseEntity.status(401).build();
        }

        MessageType type;
        try {
            type = req.getMessageType() != null
                ? MessageType.valueOf(req.getMessageType().toUpperCase())
                : MessageType.TEXT;
        } catch (IllegalArgumentException e) {
            type = MessageType.UNKNOWN;
        }

        final MessageType finalType = type;

        // El dueño escribe desde su celular: no es un cliente. Sus mensajes son respuestas para los
        // clientes que atiende o comandos (#fin, #hoy...). Ver OwnerRelayService.
        if (ownerRelay.isOwner(req.getPhone(), req.getSenderPhone())) {
            taskQueue.submit("owner", () -> ownerRelay.handleOwnerMessage(
                    req.getRemoteJid(), req.getContent(), req.getQuotedText(), req.getWaMessageId(), finalType));
            return ResponseEntity.ok().build();
        }

        // Fila por contacto: responde rápido al servicio de WhatsApp y procesa los mensajes de cada
        // cliente en orden, uno a la vez (ver PerContactTaskQueue).
        taskQueue.submit(req.getPhone(), () -> messageProcessingService.processIncomingMessage(
                req.getPhone(), req.getRemoteJid(), req.getDisplayName(),
                req.getContent(), req.getWaMessageId(), finalType,
                req.getMediaBase64(), req.getMediaMimeType()));

        return ResponseEntity.ok().build();
    }

    @PostMapping("/session-status")
    public ResponseEntity<Void> receiveSessionStatus(
            @RequestHeader(value = "X-Webhook-Secret", required = false) String secret,
            @RequestBody Map<String, Object> payload) {

        if (!props.getWhatsapp().getWebhookSecret().equals(secret)) {
            return ResponseEntity.status(401).build();
        }

        String status = (String) payload.get("status");
        String phone  = (String) payload.get("phoneNumber");
        String qr     = (String) payload.get("qrCode");

        sessionRepository.findBySessionName("default").ifPresent(session -> {
            session.setStatus(status != null ? status : "DISCONNECTED");
            if (phone != null) session.setPhoneNumber(phone);
            if (qr    != null) session.setQrCode(qr);
            session.setLastHeartbeat(LocalDateTime.now());
            if ("CONNECTED".equals(status)) {
                session.setConnectedAt(LocalDateTime.now());
                session.setErrorMessage(null);
                session.setQrCode(null);   // ya no sirve: que nadie vea un QR viejo
            } else if ("ERROR".equals(status) && payload.get("error") != null) {
                // El panel muestra este detalle ("Ese número se está usando en otro lado", etc.)
                session.setErrorMessage(String.valueOf(payload.get("error")));
            } else if (!"ERROR".equals(status)) {
                session.setErrorMessage(null);   // se recuperó: no dejar un error viejo en pantalla
            }
            sessionRepository.save(session);
        });

        // El QR NUNCA viaja por el canal en vivo: el dashboard lo pide a /api/whatsapp/qr (con login).
        Map<String, Object> wsPayload = new java.util.HashMap<>(payload);
        wsPayload.remove("qrCode");
        wsPayload.put("hasQr", qr != null);
        wsPublisher.publishSessionStatus(wsPayload);

        // Avisar al operador por push si el bot dejó de estar operativo.
        // MANUAL = el operador pulsó "Desconectar" a propósito: no molestar.
        String reason = payload.get("reason") != null ? String.valueOf(payload.get("reason")) : null;
        boolean sessionDown = "ERROR".equals(status)
                || ("DISCONNECTED".equals(status) && !"MANUAL".equals(reason))
                || ("QR_READY".equals(status) && reason != null && reason.startsWith("AUTO_RESET"));
        if (sessionDown) {
            String detail = payload.get("error") != null ? String.valueOf(payload.get("error")) : reason;
            pushNotificationService.notifySessionDown(status, detail);
        }

        return ResponseEntity.ok().build();
    }

    @PostMapping("/message-status")
    public ResponseEntity<Void> receiveMessageStatus(
            @RequestHeader(value = "X-Webhook-Secret", required = false) String secret,
            @RequestBody Map<String, Object> payload) {
        if (!props.getWhatsapp().getWebhookSecret().equals(secret)) {
            return ResponseEntity.status(401).build();
        }
        return ResponseEntity.ok().build();
    }
}

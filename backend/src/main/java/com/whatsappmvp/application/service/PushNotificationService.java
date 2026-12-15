package com.whatsappmvp.application.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.whatsappmvp.adapter.dto.request.PushSubscriptionRequest;
import com.whatsappmvp.config.AppProperties;
import com.whatsappmvp.domain.enums.MessageType;
import com.whatsappmvp.infrastructure.persistence.entity.ConversationEntity;
import com.whatsappmvp.infrastructure.persistence.entity.PushSubscriptionEntity;
import com.whatsappmvp.infrastructure.persistence.jpa.PushSubscriptionJpaRepository;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import nl.martijndwars.webpush.Encoding;
import nl.martijndwars.webpush.Notification;
import nl.martijndwars.webpush.PushService;
import org.apache.http.HttpResponse;
import org.bouncycastle.jce.provider.BouncyCastleProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.Security;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Notificaciones Web Push del dashboard.
 *
 * Cada dispositivo suscrito (celular con la app instalada, PC, etc.) recibe una
 * notificación por cada mensaje entrante de WhatsApp, incluso con la app cerrada.
 * Usa VAPID + AES128GCM (RFC 8291), soportado por Chrome, Firefox, Edge, Safari
 * e iOS 16.4+ (app agregada a la pantalla de inicio).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PushNotificationService {

    /** Anti-flood: no repetir notificación de la misma conversación antes de este tiempo. */
    private static final long THROTTLE_MS = 8_000;
    private static final int MAX_PREVIEW = 140;
    /** Anti-flood del aviso de sesión caída (un 401 genera varios eventos seguidos). */
    private static final long SESSION_ALERT_THROTTLE_MS = 10 * 60_000;

    private final AppProperties props;
    private final PushSubscriptionJpaRepository subscriptionRepository;
    private final ObjectMapper objectMapper = new ObjectMapper();

    private final Map<UUID, Long> lastNotifiedAt = new ConcurrentHashMap<>();
    private final AtomicLong lastSessionAlertAt = new AtomicLong(0);
    private final ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "push-notifier");
        t.setDaemon(true);
        return t;
    });

    private volatile PushService pushService;

    @PostConstruct
    void init() {
        if (Security.getProvider(BouncyCastleProvider.PROVIDER_NAME) == null) {
            Security.addProvider(new BouncyCastleProvider());
        }
        var push = props.getPush();
        boolean hasKeys = push.isEnabled()
                && push.getPublicKey() != null && !push.getPublicKey().isBlank()
                && push.getPrivateKey() != null && !push.getPrivateKey().isBlank();
        if (!hasKeys) {
            log.info("[Push] Deshabilitado (faltan VAPID_PUBLIC_KEY / VAPID_PRIVATE_KEY o PUSH_ENABLED=false)");
            return;
        }
        try {
            this.pushService = new PushService(
                    push.getPublicKey(),
                    push.getPrivateKey(),
                    push.getSubject());
            log.info("[Push] Web Push listo — suscripciones activas: {}", subscriptionRepository.count());
        } catch (Exception e) {
            log.error("[Push] No se pudo inicializar Web Push: {}", e.getMessage(), e);
        }
    }

    @PreDestroy
    void shutdown() {
        executor.shutdownNow();
    }

    public boolean isEnabled() {
        var push = props.getPush();
        return push.isEnabled()
                && push.getPublicKey() != null && !push.getPublicKey().isBlank()
                && push.getPrivateKey() != null && !push.getPrivateKey().isBlank()
                && pushService != null;
    }

    public String getPublicKey() {
        return props.getPush().getPublicKey();
    }

    // ── Suscripciones ────────────────────────────────────────────────────────

    @Transactional
    public void saveSubscription(PushSubscriptionRequest request) {
        if (request == null || isBlank(request.getEndpoint())
                || request.getKeys() == null
                || isBlank(request.getKeys().getP256dh()) || isBlank(request.getKeys().getAuth())) {
            throw new IllegalArgumentException("Suscripción push inválida");
        }

        String endpoint = request.getEndpoint().trim();
        LocalDateTime now = LocalDateTime.now();

        PushSubscriptionEntity entity = subscriptionRepository.findByEndpoint(endpoint)
                .orElseGet(() -> PushSubscriptionEntity.builder()
                        .endpoint(endpoint)
                        .createdAt(now)
                        .build());

        entity.setP256dh(request.getKeys().getP256dh().trim());
        entity.setAuth(request.getKeys().getAuth().trim());
        if (!isBlank(request.getUserAgent())) {
            entity.setUserAgent(request.getUserAgent().trim());
        }
        entity.setLastSeenAt(now);
        subscriptionRepository.save(entity);
        log.info("[Push] Dispositivo suscrito (total activos: {})", subscriptionRepository.count());
    }

    @Transactional
    public void removeSubscription(String endpoint) {
        if (isBlank(endpoint)) return;
        subscriptionRepository.findByEndpoint(endpoint.trim()).ifPresent(sub -> {
            subscriptionRepository.delete(sub);
            log.info("[Push] Dispositivo desuscrito");
        });
    }

    public long countSubscriptions() {
        return subscriptionRepository.count();
    }

    // ── Envío ────────────────────────────────────────────────────────────────

    /**
     * Notifica un mensaje entrante. Se ejecuta en segundo plano para no retrasar
     * la respuesta del bot al cliente.
     */
    public void notifyIncomingMessage(ConversationEntity conversation, String displayName,
                                      String phone, String content, MessageType type,
                                      boolean newConversation) {
        if (!isEnabled() || conversation == null) return;

        UUID conversationId = conversation.getId();
        long now = System.currentTimeMillis();
        Long last = lastNotifiedAt.get(conversationId);
        if (!newConversation && last != null && now - last < THROTTLE_MS) {
            return;
        }
        lastNotifiedAt.put(conversationId, now);
        if (lastNotifiedAt.size() > 500) {
            lastNotifiedAt.entrySet().removeIf(e -> now - e.getValue() > 3_600_000);
        }

        String name = isBlank(displayName) ? phone : displayName.trim();
        String preview = buildPreview(content, type);

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("title", newConversation ? "Nuevo chat · " + name : name);
        payload.put("body", preview);
        payload.put("tag", "conv-" + conversationId);
        payload.put("url", "/conversations/" + conversationId);
        payload.put("conversationId", conversationId.toString());
        payload.put("phone", phone);
        payload.put("unreadCount", conversation.getUnreadCount() != null ? conversation.getUnreadCount() : 0);
        payload.put("newConversation", newConversation);

        sendAsync(payload);
    }

    /** Un cliente necesita a una persona: aviso en el panel (además del WhatsApp al dueño). Sin throttle. */
    public void notifyHandoff(ConversationEntity conversation, String customerName, String reasonLabel) {
        if (!isEnabled() || conversation == null) return;
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("title", "🙋 " + customerName + " necesita atención");
        payload.put("body", reasonLabel != null ? reasonLabel : "El bot transfirió el chat a una persona.");
        payload.put("tag", "handoff-" + conversation.getId());
        payload.put("url", "/conversations/" + conversation.getId());
        payload.put("conversationId", conversation.getId().toString());
        sendAsync(payload);
    }

    /** Envía una notificación de prueba. Devuelve cuántos dispositivos la recibieron. */
    public int sendTest() {
        if (!isEnabled()) return 0;
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("title", "Notificaciones activas ✅");
        payload.put("body", "Así llegarán los mensajes de tus clientes de WhatsApp.");
        payload.put("tag", "wamvp-test");
        payload.put("url", "/conversations");
        return sendToAll(payload);
    }

    /**
     * Avisa al operador cuando el bot de WhatsApp deja de estar operativo:
     * sesión cerrada por WhatsApp (401), QR esperando escaneo o error de conexión.
     *
     * Sin esto, una sesión caída solo se nota cuando un cliente lleva horas sin
     * respuesta. Se aplica un anti-flood porque un 401 genera varios eventos seguidos.
     */
    public void notifySessionDown(String status, String reason) {
        if (!isEnabled()) return;

        long now = System.currentTimeMillis();
        long last = lastSessionAlertAt.get();
        if (last != 0 && now - last < SESSION_ALERT_THROTTLE_MS) return;
        if (!lastSessionAlertAt.compareAndSet(last, now)) return;

        String body;
        if ("QR_READY".equals(status)) {
            body = "La sesión se cerró. Abre el panel y escanea el código QR para reconectar.";
        } else if (!isBlank(reason)) {
            body = "El bot dejó de responder (" + reason + "). Abre el panel para reconectar.";
        } else {
            body = "El bot dejó de responder. Abre el panel para reconectar.";
        }

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("title", "⚠️ WhatsApp desconectado");
        payload.put("body", body);
        payload.put("tag", "wamvp-session");
        payload.put("url", "/whatsapp");
        payload.put("sessionAlert", true);
        sendAsync(payload);
    }

    private void sendAsync(Map<String, Object> payload) {
        executor.submit(() -> {
            try {
                sendToAll(payload);
            } catch (Exception e) {
                log.warn("[Push] Error enviando notificación: {}", e.getMessage());
            }
        });
    }

    private int sendToAll(Map<String, Object> payload) {
        if (!isEnabled()) return 0;

        String json;
        try {
            json = objectMapper.writeValueAsString(payload);
        } catch (Exception e) {
            log.warn("[Push] Payload inválido: {}", e.getMessage());
            return 0;
        }

        List<PushSubscriptionEntity> subscriptions = subscriptionRepository.findAll();
        if (subscriptions.isEmpty()) return 0;

        AtomicInteger sent = new AtomicInteger();
        for (PushSubscriptionEntity sub : subscriptions) {
            try {
                Notification notification = new Notification(
                        sub.getEndpoint(), sub.getP256dh(), sub.getAuth(),
                        json.getBytes(StandardCharsets.UTF_8));

                HttpResponse response = pushService.send(notification, Encoding.AES128GCM);
                int status = response.getStatusLine().getStatusCode();

                if (status >= 200 && status < 300) {
                    sent.incrementAndGet();
                } else if (status == 404 || status == 410) {
                    // El navegador revocó la suscripción: limpiarla.
                    log.info("[Push] Suscripción expirada (HTTP {}) — eliminando", status);
                    deleteStale(sub.getId());
                } else {
                    log.warn("[Push] Envío rechazado HTTP {}: {}", status, safeReason(sub.getEndpoint()));
                }
            } catch (Exception e) {
                log.warn("[Push] Fallo enviando a {}: {}", safeReason(sub.getEndpoint()), e.getMessage());
            }
        }
        return sent.get();
    }

    private void deleteStale(UUID id) {
        subscriptionRepository.findById(id).ifPresent(subscriptionRepository::delete);
    }

    private String buildPreview(String content, MessageType type) {
        if (content != null && !content.isBlank()) {
            String text = content.trim().replaceAll("\\s+", " ");
            return text.length() > MAX_PREVIEW ? text.substring(0, MAX_PREVIEW - 1) + "…" : text;
        }
        if (type == null) return "Nuevo mensaje";
        return switch (type) {
            case IMAGE -> "📷 Envió una imagen";
            case VIDEO -> "🎥 Envió un video";
            case AUDIO -> "🎤 Envió una nota de voz";
            case DOCUMENT -> "📄 Envió un documento";
            case LOCATION -> "📍 Compartió su ubicación";
            case STICKER -> "😊 Envió un sticker";
            default -> "Nuevo mensaje";
        };
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    /** No loguear la URL completa del endpoint (contiene el token del dispositivo). */
    private static String safeReason(String endpoint) {
        if (endpoint == null) return "endpoint nulo";
        try {
            URI uri = URI.create(endpoint);
            return uri.getHost();
        } catch (Exception e) {
            return "endpoint";
        }
    }
}

package com.whatsappmvp.adapter.in.web;

import com.whatsappmvp.adapter.dto.request.PushSubscriptionRequest;
import com.whatsappmvp.adapter.dto.response.ApiResponse;
import com.whatsappmvp.application.service.PushNotificationService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/**
 * Suscripciones de notificaciones push del dashboard.
 * El dashboard pide la llave pública VAPID, se suscribe con el navegador
 * y registra el endpoint aquí. El backend envía la notificación en cada mensaje entrante.
 */
@Slf4j
@RestController
@RequestMapping("/api/push")
@RequiredArgsConstructor
public class PushController {

    private final PushNotificationService pushService;

    /** Llave pública VAPID + si el push está habilitado en el servidor. */
    @GetMapping("/config")
    public ResponseEntity<ApiResponse<Map<String, Object>>> config() {
        return ResponseEntity.ok(ApiResponse.ok(Map.of(
                "enabled", pushService.isEnabled(),
                "publicKey", pushService.getPublicKey() != null ? pushService.getPublicKey() : "",
                "subscriptions", pushService.countSubscriptions()
        )));
    }

    @PostMapping("/subscriptions")
    public ResponseEntity<ApiResponse<Void>> subscribe(@RequestBody PushSubscriptionRequest request) {
        try {
            pushService.saveSubscription(request);
            return ResponseEntity.ok(ApiResponse.ok("Dispositivo suscrito", null));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(ApiResponse.error(e.getMessage()));
        }
    }

    @PostMapping("/unsubscribe")
    public ResponseEntity<ApiResponse<Void>> unsubscribe(@RequestBody Map<String, String> body) {
        pushService.removeSubscription(body.get("endpoint"));
        return ResponseEntity.ok(ApiResponse.ok("Dispositivo desuscrito", null));
    }

    /** Envía una notificación de prueba a todos los dispositivos suscritos. */
    @PostMapping("/test")
    public ResponseEntity<ApiResponse<Map<String, Object>>> test() {
        if (!pushService.isEnabled()) {
            return ResponseEntity.ok(ApiResponse.error(
                    "Las notificaciones no están configuradas en el servidor (VAPID)."));
        }
        int sent = pushService.sendTest();
        return ResponseEntity.ok(ApiResponse.ok("Notificación enviada",
                Map.of("devices", sent, "subscriptions", pushService.countSubscriptions())));
    }
}

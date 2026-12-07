package com.whatsappmvp.adapter.dto.request;

import lombok.Data;

/**
 * Suscripción Web Push tal como la envía el navegador
 * (JSON de PushSubscription.toJSON()).
 */
@Data
public class PushSubscriptionRequest {

    private String endpoint;
    private Keys keys;
    private String userAgent;

    @Data
    public static class Keys {
        private String p256dh;
        private String auth;
    }
}

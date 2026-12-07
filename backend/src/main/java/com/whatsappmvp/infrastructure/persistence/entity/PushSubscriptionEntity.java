package com.whatsappmvp.infrastructure.persistence.entity;

import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDateTime;
import java.util.UUID;

/**
 * Suscripción Web Push de un dispositivo del dashboard (celular/PC).
 * El endpoint es único: una fila por navegador/dispositivo suscrito.
 */
@Entity
@Table(name = "push_subscriptions")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PushSubscriptionEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    /** URL del servicio push del navegador (FCM, Mozilla, Apple...). */
    @Column(nullable = false, unique = true, columnDefinition = "text")
    private String endpoint;

    /** Clave pública del usuario (curva P-256, base64url). */
    @Column(nullable = false, columnDefinition = "text")
    private String p256dh;

    /** Secreto de autenticación del usuario (base64url). */
    @Column(nullable = false, columnDefinition = "text")
    private String auth;

    @Column(name = "user_agent", columnDefinition = "text")
    private String userAgent;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    @Column(name = "last_seen_at", nullable = false)
    private LocalDateTime lastSeenAt;
}

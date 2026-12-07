-- V35 — Suscripciones Web Push del dashboard.
-- El dashboard (PWA instalada en el celular) se suscribe y el backend le envía
-- una notificación por cada mensaje entrante de WhatsApp, aunque la app esté cerrada.
-- No destructiva.

CREATE TABLE IF NOT EXISTS push_subscriptions (
    id           UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    endpoint     TEXT NOT NULL UNIQUE,
    p256dh       TEXT NOT NULL,
    auth         TEXT NOT NULL,
    user_agent   TEXT,
    created_at   TIMESTAMP NOT NULL DEFAULT NOW(),
    last_seen_at TIMESTAMP NOT NULL DEFAULT NOW()
);

-- V37 — Reseñas después de la visita. Al día siguiente de una reserva confirmada el bot pregunta cómo le fue:
-- 4-5 estrellas → enlace de reseña en Google; 1-3 → se le pregunta qué pasó y se avisa al dueño;
-- "No pude ir" → attended = false (cuenta para el reporte semanal). Solo agrega columnas.

ALTER TABLE reservations ADD COLUMN IF NOT EXISTS review_requested_at TIMESTAMP;
ALTER TABLE reservations ADD COLUMN IF NOT EXISTS review_rating SMALLINT;
ALTER TABLE reservations ADD COLUMN IF NOT EXISTS review_comment TEXT;
ALTER TABLE reservations ADD COLUMN IF NOT EXISTS attended BOOLEAN;

-- Enlace "Escribir una reseña" de Google Business del restaurante (se configura en el panel)
ALTER TABLE business_config ADD COLUMN IF NOT EXISTS google_review_url VARCHAR(500);

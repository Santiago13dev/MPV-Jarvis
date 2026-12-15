-- V36 — El dueño atiende por WhatsApp (no necesita el panel web).
-- Cada chat transferido recibe un número corto y estable ("Chat #12") para que el dueño
-- pueda elegir a quién le responde desde su WhatsApp. El chat activo del dueño se guarda en
-- business_config (un solo dueño). reminder_sent_at evita mandar dos veces el recordatorio
-- de la reserva. Todo es aditivo: no borra ni cambia datos existentes.

ALTER TABLE conversations ADD COLUMN IF NOT EXISTS handoff_number INTEGER;
CREATE UNIQUE INDEX IF NOT EXISTS ux_conversations_handoff_number
    ON conversations (handoff_number) WHERE handoff_number IS NOT NULL;
CREATE SEQUENCE IF NOT EXISTS conversation_handoff_seq START WITH 1;

ALTER TABLE business_config ADD COLUMN IF NOT EXISTS owner_active_conversation_id UUID;

ALTER TABLE reservations ADD COLUMN IF NOT EXISTS reminder_sent_at TIMESTAMP;

-- Veces que el cliente pidió una hora por fuera del horario de reservas: a la segunda lo atiende el dueño.
ALTER TABLE reservation_drafts ADD COLUMN IF NOT EXISTS off_hours_attempts INTEGER NOT NULL DEFAULT 0;

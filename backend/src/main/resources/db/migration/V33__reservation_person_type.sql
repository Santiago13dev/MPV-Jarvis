-- V33 — Tipo de persona (natural/jurídica) al inicio del flujo de reserva.
-- null = aún no preguntado; NATURAL = persona natural; JURIDICA = persona jurídica (se transfiere a asesor).

ALTER TABLE reservation_drafts ADD COLUMN IF NOT EXISTS person_type VARCHAR(10);

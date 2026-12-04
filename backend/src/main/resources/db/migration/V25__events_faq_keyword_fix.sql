-- V25 — La FAQ "¿Hacen eventos privados?" tenía la keyword suelta "privado", que matcheaba
-- "reserva vip privado" y anteponía la FAQ de eventos a la pregunta de cuántas personas.
-- Se quita "privado" para que no se cuele cuando el cliente elige el tipo VIP.

UPDATE faq_items
SET keywords = ARRAY['evento privado', 'eventos privados', 'evento', 'eventos', 'reunion', 'reunión']
WHERE question = '¿Hacen eventos privados?';

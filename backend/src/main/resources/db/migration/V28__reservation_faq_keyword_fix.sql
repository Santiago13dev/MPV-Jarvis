-- V28 — "¿cómo funcionan las reservas?" caía en "¿Puedo pagar la reserva en efectivo?"
-- porque esa FAQ tenía la keyword suelta "reserva", que matchea cualquier mención de "reserva(s)".
-- Se quita esa keyword genérica y se amplía "¿Cómo puedo reservar?".

UPDATE faq_items
SET keywords = ARRAY['efectivo','pagar reserva','pago reserva','reserva en efectivo','pagar la reserva en efectivo']
WHERE question = '¿Puedo pagar la reserva en efectivo?';

UPDATE faq_items
SET keywords = ARRAY['como puedo reservar','como reservo','como se reserva','como hago una reserva',
                     'como funcionan las reservas','funcionan las reservas','hacer una reserva',
                     'quiero reservar','reservar']
WHERE question = '¿Cómo puedo reservar?';

-- V23 — "¿Cuánto vale reservar?" seguía cayendo en "¿Cómo puedo reservar?".
-- Ambas FAQs empataban en score (la keyword "reservar" pesa igual que la frase de precio) y el
-- desempate lo ganaba la de prioridad 90. El precio sube a 91: solo gana cuando el mensaje trae
-- además una frase de precio, así que "quiero reservar" y "cómo reservo" no se ven afectados.

UPDATE faq_items
SET priority = 91
WHERE question = '¿Cuánto cuesta una reserva normal?';

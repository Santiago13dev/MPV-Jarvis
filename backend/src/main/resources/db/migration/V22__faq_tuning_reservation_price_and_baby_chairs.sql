-- V22 — Ajuste de matching de dos FAQs de V21.
-- 1) "¿Cuánto cuesta una reserva normal?" perdía contra "¿Puedo pagar la reserva en efectivo?"
--    porque la palabra "reserva" pesaba más que la frase de precio. Se agregan variantes y
--    prioridad para que gane la intención de precio.
-- 2) "¿Tienen sillas para bebés?" empataba con "¿Puedo ir con niños?" y ganaba esta última por
--    la keyword suelta "bebes"; se quita esa keyword y se sube la prioridad de sillas.

UPDATE faq_items
SET keywords = ARRAY['cuanto cuesta una reserva', 'cuanto cuesta reservar', 'cuanto vale reservar',
                     'cuanto vale la reserva', 'cuanto cuesta la reserva', 'cuesta la reserva',
                     'precio de la reserva', 'precio reserva', 'valor de la reserva',
                     'tarifa', 'cobran por reservar', 'hay que pagar para reservar'],
    priority = 87
WHERE question = '¿Cuánto cuesta una reserva normal?';

UPDATE faq_items
SET priority = 67
WHERE question = '¿Tienen sillas para bebés?';

UPDATE faq_items
SET keywords = array_remove(coalesce(keywords, ARRAY[]::text[]), 'bebes')
WHERE question = '¿Puedo ir con niños?';

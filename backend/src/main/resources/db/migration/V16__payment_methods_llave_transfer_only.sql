-- V16 — Medios de pago: solo Llave y transferencia (sin efectivo ni Nequi).
-- Actualiza los textos de pago de la configuración y de las FAQs que todavía los mencionan.

UPDATE restaurant_settings
SET payment_instructions = '💳 Llave: 314 261 7362 (Roberto)' || E'\n' || 'También puedes pagar por transferencia.'
WHERE payment_instructions IS NOT NULL
  AND (payment_instructions ILIKE '%efectivo%' OR payment_instructions ILIKE '%nequi%');

UPDATE faq_items
SET answer = 'No aceptamos efectivo. Puedes pagar por Llave al 314 261 7362 (Roberto) o por transferencia.'
WHERE question = '¿Aceptan efectivo?';

UPDATE faq_items
SET answer = 'No aceptamos Nequi. Puedes pagar por Llave al 314 261 7362 (Roberto) o por transferencia.'
WHERE question = '¿Aceptan Nequi?';

UPDATE faq_items
SET answer = 'No manejamos tarjeta ni efectivo. Los medios disponibles son Llave y transferencia.'
WHERE question = '¿Aceptan tarjeta?';

UPDATE faq_items
SET answer = 'Sí, aceptamos Llave al 314 261 7362 (Roberto) y transferencia.'
WHERE (answer ILIKE '%efectivo%' OR answer ILIKE '%nequi%')
  AND question NOT IN ('¿Aceptan efectivo?', '¿Aceptan Nequi?', '¿Aceptan tarjeta?');

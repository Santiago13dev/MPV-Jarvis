-- V17 — Nequi se acepta y equivale a Llave (mismo número). Sin efectivo.

UPDATE restaurant_settings
SET payment_instructions = '💳 Llave o Nequi: 314 261 7362 (Roberto)' || E'\n' || 'También puedes pagar por transferencia.'
WHERE payment_instructions IS NOT NULL;

UPDATE faq_items
SET answer = 'No aceptamos efectivo. Puedes pagar por Llave o Nequi al 314 261 7362 (Roberto), o por transferencia.'
WHERE question = '¿Aceptan efectivo?';

UPDATE faq_items
SET answer = 'Sí, aceptamos Nequi al 314 261 7362 (Roberto), igual que Llave.'
WHERE question = '¿Aceptan Nequi?';

UPDATE faq_items
SET answer = 'No manejamos tarjeta ni efectivo. Los medios disponibles son Llave, Nequi y transferencia.'
WHERE question = '¿Aceptan tarjeta?';

UPDATE faq_items
SET answer = 'Sí, aceptamos Llave o Nequi al 314 261 7362 (Roberto) y transferencia.'
WHERE question IN ('¿Aceptan Llave?', '¿Cuáles son los métodos de pago?', '¿Cómo pago mi reserva?',
                   '¿Qué medios de pago reciben?');

-- V19 — En el restaurante se acepta efectivo; el pago de reservas NO es en efectivo
-- (solo Llave, Nequi o transferencia).

UPDATE faq_items
SET answer = 'Sí, en el restaurante aceptamos efectivo. Para reservar, el pago se hace solo por Llave, Nequi o transferencia.'
WHERE question = '¿Aceptan efectivo?';

UPDATE faq_items
SET answer = 'No manejamos tarjeta. En el restaurante puedes pagar en efectivo, Llave, Nequi o transferencia. Para reservar, el pago es por Llave, Nequi o transferencia.'
WHERE question = '¿Aceptan tarjeta?';

UPDATE faq_items
SET answer = 'En el restaurante puedes pagar en efectivo, por Llave, Nequi o transferencia. Para reservar, el pago es por Llave, Nequi o transferencia.'
WHERE question IN ('¿Cuáles son los métodos de pago?', '¿Qué medios de pago reciben?');

UPDATE faq_items
SET answer = 'Para pagar tu reserva usa Llave o Nequi al 314 261 7362 (Roberto), o transferencia. No se paga en efectivo.'
WHERE question IN ('¿Cómo pago mi reserva?', '¿Aceptan Llave?');

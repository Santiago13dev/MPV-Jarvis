-- V24 — Ajustes de copy y nombre de pago tras pruebas con clientes reales.
-- 1) Pago: titular "Roberto Ruiz" (antes "Roberto") y se quita la frase "también puedes pagar por transferencia".
-- 2) VIP: se quita la frase "solo uno por día" de los mensajes al cliente (la regla de negocio se mantiene).
-- 3) La FAQ de celebración dejaba de re-preguntar fecha/hora/personas justo cuando el cliente ya las dio.

-- ── 1) Instrucciones de pago ──────────────────────────────────────────────
UPDATE restaurant_settings
SET payment_instructions = '💳 Llave o Nequi: 314 261 7362 (Roberto Ruiz)'
WHERE payment_instructions IS NOT NULL;

UPDATE faq_items
SET answer = replace(answer, '(Roberto)', '(Roberto Ruiz)')
WHERE answer LIKE '%(Roberto)%';

-- ── 2) Quitar "solo uno por día" de los textos de VIP ─────────────────────
UPDATE faq_items
SET answer = replace(answer, 'el espacio VIP (solo uno por día)', 'el espacio VIP')
WHERE question = '¿Hacen eventos privados?';

UPDATE faq_items
SET answer = replace(answer, '(solo uno por día)', '')
WHERE question = '¿Hay reservas VIP?';

UPDATE faq_items
SET answer = replace(answer, 'exclusivo: solo hay un espacio disponible por día.', 'exclusivo.')
WHERE question = '¿Qué incluye el espacio VIP?';

-- ── 3) La FAQ de celebración no vuelve a pedir fecha/hora/personas ────────
UPDATE faq_items
SET answer = replace(answer, ' 🎉. Dime fecha, hora y personas y te lo dejo listo.', ' 🎉')
WHERE question = '¿Qué incluye la celebración?';

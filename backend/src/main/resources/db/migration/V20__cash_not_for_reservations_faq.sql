-- V20 — FAQ específica: el pago de la reserva no es en efectivo.
INSERT INTO faq_items (question, answer, keywords, priority, is_active)
SELECT '¿Puedo pagar la reserva en efectivo?',
       'No, el pago de la reserva no es en efectivo: se paga solo por Llave, Nequi o transferencia. En el restaurante sí aceptamos efectivo cuando vienes a comer.',
       ARRAY['efectivo', 'reserva', 'pagar reserva', 'pago reserva'],
       80,
       true
WHERE NOT EXISTS (SELECT 1 FROM faq_items WHERE question = '¿Puedo pagar la reserva en efectivo?');

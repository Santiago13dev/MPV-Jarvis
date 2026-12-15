-- V39 — Se acepta Daviplata, al mismo número de Nequi y Llave (314 261 7362, Roberto Ruiz).
-- Solo cambia textos que todavía no mencionan Daviplata (seguro de correr en producción).

UPDATE faq_items
SET answer = replace(replace(replace(replace(answer,
        'Llave o Nequi', 'Llave, Nequi o Daviplata'),
        'Llave, Nequi o transferencia', 'Llave, Nequi, Daviplata o transferencia'),
        'Llave, Nequi y transferencia', 'Llave, Nequi, Daviplata y transferencia'),
        'igual que Llave.', 'igual que Llave y Daviplata.')
WHERE answer ILIKE '%nequi%' AND answer NOT ILIKE '%daviplata%';

UPDATE restaurant_settings
SET payment_instructions = replace(payment_instructions, 'Llave o Nequi', 'Llave, Nequi o Daviplata')
WHERE payment_instructions ILIKE '%nequi%' AND payment_instructions NOT ILIKE '%daviplata%';

INSERT INTO faq_items (question, answer, keywords, priority, is_active)
SELECT '¿Aceptan Daviplata?',
       'Sí 🙌 aceptamos Daviplata al mismo número de Nequi y Llave: *314 261 7362* (Roberto Ruiz).',
       ARRAY['daviplata', 'davi plata', 'davivienda', 'daviplata numero', 'pagar por daviplata'],
       83, true
WHERE NOT EXISTS (SELECT 1 FROM faq_items WHERE question = '¿Aceptan Daviplata?');

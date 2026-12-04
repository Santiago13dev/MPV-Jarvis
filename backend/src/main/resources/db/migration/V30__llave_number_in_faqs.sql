-- V30 — 1) La explicación de reservas incluye el número de Llave.
--        2) Nueva FAQ que da el número de Llave/Nequi para pagar.

UPDATE faq_items
SET answer = 'Te explico cómo funciona una reserva con nosotros 😊' || E'\n\n' ||
       '• Escribes *quiero reservar* y te voy guiando con preguntas: día, hora, cuántas personas, el motivo y si quieres decoración y postre.' || E'\n' ||
       '• El sistema revisa la disponibilidad en tiempo real y te muestra el precio antes de confirmar.' || E'\n' ||
       '• La reserva normal es solo para guardar el espacio (sin costo); la celebración (decoración + postre) y el espacio VIP tienen un valor aparte.' || E'\n' ||
       '• Al confirmar aparto tu espacio y te doy el número de reserva; para dejarla en firme pagas por Llave o Nequi al 314 261 7362 (Roberto Ruiz) y me envías el comprobante.' || E'\n\n' ||
       'Cuando quieras, escríbeme *quiero reservar* y empezamos 🐷'
WHERE question = '¿Cómo funcionan las reservas?';

INSERT INTO faq_items (question, answer, keywords, priority, is_active)
SELECT '¿Cuál es el número de Llave para pagar?',
       'Puedes pagar por Llave o Nequi al *314 261 7362* (Roberto Ruiz), o por transferencia. ' ||
       'No se paga en efectivo.',
       ARRAY['numero de llave','cual es la llave','numero para pagar','numero de nequi',
             'a que numero pago','cuenta llave','cuenta nequi','donde pago','llave numero','como pago'],
       84, true
WHERE NOT EXISTS (SELECT 1 FROM faq_items WHERE question = '¿Cuál es el número de Llave para pagar?');

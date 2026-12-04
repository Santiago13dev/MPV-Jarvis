-- V29 — "¿cómo funcionan las reservas?" debe explicar el proceso, NO pedir datos
-- (pedir datos suena contradictorio cuando después entra el módulo de reservas con su encuesta).

INSERT INTO faq_items (question, answer, keywords, priority, is_active)
SELECT '¿Cómo funcionan las reservas?',
       'Te explico cómo funciona una reserva con nosotros 😊' || E'\n\n' ||
       '• Escribes *quiero reservar* y te voy guiando con preguntas: día, hora, cuántas personas, el motivo y si quieres decoración y postre.' || E'\n' ||
       '• El sistema revisa la disponibilidad en tiempo real y te muestra el precio antes de confirmar.' || E'\n' ||
       '• La reserva normal es solo para guardar el espacio (sin costo); la celebración (decoración + postre) y el espacio VIP tienen un valor aparte.' || E'\n' ||
       '• Al confirmar aparto tu espacio y te doy el número de reserva; para dejarla en firme pagas por Llave o Nequi y me envías el comprobante.' || E'\n\n' ||
       'Cuando quieras, escríbeme *quiero reservar* y empezamos 🐷',
       ARRAY['como funcionan las reservas','funcionan las reservas','como funciona la reserva',
             'como funciona una reserva','proceso de reserva','como es el proceso de reserva',
             'como funciona la reservacion','reservacion'],
       92, true
WHERE NOT EXISTS (SELECT 1 FROM faq_items WHERE question = '¿Cómo funcionan las reservas?');

-- "¿Cómo puedo reservar?" deja de pedir datos: solo apunta a iniciar el flujo.
UPDATE faq_items
SET answer = 'Escríbeme *quiero reservar* y te voy guiando paso a paso 😊',
    keywords = ARRAY['como puedo reservar','como reservo','como se reserva','como hago una reserva',
                     'hacer una reserva','quiero reservar','reservar']
WHERE question = '¿Cómo puedo reservar?';

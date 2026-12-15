-- V38 — "¿tienen tinto?" no encontraba respuesta: el tinto de cortesía solo aparecía dentro de la
-- respuesta de "¿Qué tipo de comida venden?" (V27) y la palabra "tinto" no era keyword → caía a la IA.
-- Condicional (NOT EXISTS): no toca nada si en producción ya existe una FAQ con esa pregunta.

INSERT INTO faq_items (question, answer, keywords, priority, is_active)
SELECT '¿Tienen tinto?',
       'Sí ☕ el tinto es por cortesía de la casa.',
       ARRAY['tinto', 'tintico', 'tinticos', 'cafe', 'cafecito', 'tienen cafe', 'tinto gratis', 'regalan tinto'],
       70, true
WHERE NOT EXISTS (SELECT 1 FROM faq_items WHERE question = '¿Tienen tinto?');

INSERT INTO faq_items (question, answer, keywords, priority, is_active)
SELECT '¿Qué bebidas tienen?',
       'Tenemos licores, cócteles y cerveza 🍻, y el tinto es por cortesía de la casa ☕. ' ||
       '¿Quieres que te envíe el menú?',
       ARRAY['bebidas', 'que bebidas', 'que tienen de tomar', 'para tomar', 'algo de tomar', 'que venden de tomar'],
       62, true
WHERE NOT EXISTS (SELECT 1 FROM faq_items WHERE question = '¿Qué bebidas tienen?');

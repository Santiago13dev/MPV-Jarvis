-- V26 — FAQs de parqueadero (gratis) y licor (no llevar, se vende en el restaurante).

INSERT INTO faq_items (question, answer, keywords, priority, is_active)
SELECT '¿Cobran el parqueadero?',
       'No, el parqueadero es público y no se cobra. Es atendido por personas que viven de la propina, ' ||
       'así que la propina es bienvenida 🙌',
       ARRAY['cobran parqueadero', 'cobran el parqueadero', 'costo parqueadero', 'parqueadero gratis',
             'cuanto cuesta el parqueadero', 'propina', 'cobro parqueadero', 'parqueadero publico', 'gratis'],
       71, true
WHERE NOT EXISTS (SELECT 1 FROM faq_items WHERE question = '¿Cobran el parqueadero?');

INSERT INTO faq_items (question, answer, keywords, priority, is_active)
SELECT '¿Puedo llevar mi propio licor?',
       'No, por favor no lleves licor. En el restaurante vendemos una amplia gama de licores, cócteles ' ||
       'y cerveza 🍻',
       ARRAY['llevar licor', 'llevar trago', 'trago', 'licor', 'cerveza', 'cocteles', 'cócteles',
             'alcohol', 'propio licor', 'mi trago', 'entrar con licor'],
       66, true
WHERE NOT EXISTS (SELECT 1 FROM faq_items WHERE question = '¿Puedo llevar mi propio licor?');

-- V40 — FAQs con los platos y precios del menú oficial (PDF "MENU bendito chicharron").
-- Para que el bot conteste "¿cuánto vale el chicharrón?", "¿tienen pollo?", "¿qué picadas hay?"…
-- sin ir a la IA. Condicionales (NOT EXISTS): no tocan FAQs que ya existan en producción.
-- Si cambian los precios, se editan en el panel → Ajustes → Respuestas del bot.

INSERT INTO faq_items (question, answer, keywords, priority, is_active)
SELECT '¿Cuánto vale el chicharrón?',
       'Nuestro *Chicharrón 100 pies* vale $40.000: chicharrón crujiente con papa, yuca y arepa boyacense 🐷' || E'\n' ||
       'De entrada están los *Crujientes del Patrón* ($20.000): 4 tiras de chicharrón con guacamole y salsa.' || E'\n\n' ||
       '¿Quieres ver el menú completo? Escribe *menú* y te lo envío.',
       ARRAY['cuanto vale el chicharron', 'cuanto cuesta el chicharron', 'precio del chicharron',
             'chicharron 100 pies', '100 pies', 'plato de chicharron', 'valor del chicharron'],
       78, true
WHERE NOT EXISTS (SELECT 1 FROM faq_items WHERE question = '¿Cuánto vale el chicharrón?');

INSERT INTO faq_items (question, answer, keywords, priority, is_active)
SELECT '¿Qué me recomiendan?',
       'Nuestra especialidad es el chicharrón 🐷' || E'\n' ||
       '• *Chicharrón 100 pies* — $40.000' || E'\n' ||
       '• *Tricerdo* (costilla, panceta y bondiola al barril) — $39.000' || E'\n' ||
       '• Para compartir, las *Picadas* desde $58.000' || E'\n\n' ||
       'Escribe *menú* y te envío la carta completa con fotos.',
       ARRAY['recomiendan', 'recomienda', 'recomendacion', 'su especialidad', 'la especialidad', 'plato estrella',
             'que es lo mejor', 'lo mas pedido', 'que pido', 'que me aconseja'],
       72, true
WHERE NOT EXISTS (SELECT 1 FROM faq_items WHERE question = '¿Qué me recomiendan?');

INSERT INTO faq_items (question, answer, keywords, priority, is_active)
SELECT '¿Tienen picadas para compartir?',
       '¡Sí! 🍖' || E'\n' ||
       '• *Picada 1* — $58.000' || E'\n' ||
       '• *Picada 2* — $78.000' || E'\n' ||
       'Las dos traen costilla, panceta y bondiola con papa, plátano maduro, arepa boyacense y chorizo.' || E'\n' ||
       '• *Picada 3* — $135.000: una gallina pequeña, costilla, panceta, bondiola, chicharrón, rellena y chorizo, ' ||
       'con papa, plátano maduro y arepa boyacense.',
       ARRAY['picada', 'picadas', 'para compartir', 'picada 1', 'picada 2', 'picada 3', 'bandeja para compartir'],
       74, true
WHERE NOT EXISTS (SELECT 1 FROM faq_items WHERE question = '¿Tienen picadas para compartir?');

INSERT INTO faq_items (question, answer, keywords, priority, is_active)
SELECT '¿Qué platos hay al barril?',
       'Nuestros *Señores del Barril* 🔥' || E'\n' ||
       '• *Tricerdo* (costilla, panceta y bondiola) — $39.000' || E'\n' ||
       '• *Bondiola* — $39.000' || E'\n' ||
       '• *Panceta* — $39.000' || E'\n' ||
       '• *La Bendita Costillona* (con yuca y patacones) — $42.000' || E'\n' ||
       'Se acompañan con papa, plátano maduro y arepa boyacense (la Costillona con yuca y patacones).',
       ARRAY['al barril', 'del barril', 'el barril', 'señores del barril', 'senores del barril', 'tricerdo', 'bondiola', 'panceta', 'ahumado'],
       70, true
WHERE NOT EXISTS (SELECT 1 FROM faq_items WHERE question = '¿Qué platos hay al barril?');

INSERT INTO faq_items (question, answer, keywords, priority, is_active)
SELECT '¿Tienen costilla?',
       'Sí 🍖 *La Bendita Costillona* ($42.000): costilla de cerdo con la piel dorada y crocante, con yuca y patacones. ' ||
       'También viene en el *Tricerdo* ($39.000) y en las *Picadas*.',
       ARRAY['costilla', 'costillas', 'costillona', 'costilla de cerdo'],
       68, true
WHERE NOT EXISTS (SELECT 1 FROM faq_items WHERE question = '¿Tienen costilla?');

INSERT INTO faq_items (question, answer, keywords, priority, is_active)
SELECT '¿Tienen pollo?',
       'Sí 🐔' || E'\n' ||
       '• *Pechuga a la plancha* — $30.000 (con papa francesa y ensalada)' || E'\n' ||
       '• *Pechuga gratinada* (con queso) — $32.000' || E'\n' ||
       'Para los niños: *Nuggets* de pollo con papa francesa — $15.000.',
       ARRAY['pollo', 'pechuga', 'pechuga a la plancha', 'pechuga gratinada', 'algo de pollo'],
       68, true
WHERE NOT EXISTS (SELECT 1 FROM faq_items WHERE question = '¿Tienen pollo?');

INSERT INTO faq_items (question, answer, keywords, priority, is_active)
SELECT '¿Tienen carne de res?',
       'Sí 🥩' || E'\n' ||
       '• *Churrasco* a la parrilla, con papa francesa, ensalada y chimichurri — $39.000' || E'\n' ||
       '• *Sobrebarriga al horno* (papa, arroz y ensalada) — $38.000' || E'\n' ||
       '• *Sobrebarriga a la criolla* (papa, yuca y arroz) — $38.000' || E'\n' ||
       '• *Cola de res a la criolla* — $40.000',
       ARRAY['carne de res', 'churrasco', 'la sobrebarriga', 'tienen sobrebarriga', 'sobrebarriga al', 'sobre barriga', 'cola de res', 'carne asada', 'algo de res'],
       68, true
WHERE NOT EXISTS (SELECT 1 FROM faq_items WHERE question = '¿Tienen carne de res?');

INSERT INTO faq_items (question, answer, keywords, priority, is_active)
SELECT '¿Qué entradas tienen?',
       'Nuestras *Benditas Entradas* 😋' || E'\n' ||
       '• Crujientes del Patrón — $20.000' || E'\n' ||
       '• Las Montañeras del Bendito (3 patacones con guacamole y carne desmechada) — $19.000' || E'\n' ||
       '• Choripapa — $15.000' || E'\n' ||
       '• Salchipapas — $15.000' || E'\n' ||
       '• Patacón con ahogado — $10.000',
       ARRAY['las entradas', 'de entrada', 'para entrada', 'que entradas', 'tienen entradas', 'para picar', 'algo para picar', 'aperitivo', 'choripapa', 'salchipapa', 'salchipapas'],
       66, true
WHERE NOT EXISTS (SELECT 1 FROM faq_items WHERE question = '¿Qué entradas tienen?');

INSERT INTO faq_items (question, answer, keywords, priority, is_active)
SELECT '¿Tienen sopa?',
       'Sí 🍲 *Mini sopa* — $10.000 y *Sopa del día* — $20.000 (el plato cambia cada día).',
       ARRAY['sopa', 'sopas', 'sopa del dia', 'mini sopa'],
       64, true
WHERE NOT EXISTS (SELECT 1 FROM faq_items WHERE question = '¿Tienen sopa?');

INSERT INTO faq_items (question, answer, keywords, priority, is_active)
SELECT '¿Tienen frijolada?',
       'Sí 🫘 *Frijolada* — $38.000: frijoles, arroz, chicharrón, chorizo, carne molida, huevo, aguacate y arepa.',
       ARRAY['frijolada', 'frijoles', 'frisoles'],
       64, true
WHERE NOT EXISTS (SELECT 1 FROM faq_items WHERE question = '¿Tienen frijolada?');

INSERT INTO faq_items (question, answer, keywords, priority, is_active)
SELECT '¿Qué son los enchicharronados?',
       'Son platos de la casa a $28.000 cada uno 🐷' || E'\n' ||
       '• *Plátano enchicharronado*: plátano maduro con cerdo picado, chicharrón y queso doble crema.' || E'\n' ||
       '• *Ceviche enchicharronado*: cerdo picado, chicharrón, maíz, mango, pimentón, cebolla y tostones.',
       ARRAY['enchicharronado', 'enchicharronados', 'ceviche', 'platano enchicharronado', 'maduro con chicharron'],
       64, true
WHERE NOT EXISTS (SELECT 1 FROM faq_items WHERE question = '¿Qué son los enchicharronados?');

INSERT INTO faq_items (question, answer, keywords, priority, is_active)
SELECT '¿Tienen patacones?',
       'Sí 😋 *Patacón con ahogado* — $10.000, y *Las Montañeras del Bendito* — $19.000 ' ||
       '(3 patacones con guacamole y carne desmechada).',
       ARRAY['patacon', 'patacones', 'tostones', 'las montañeras', 'las montaneras'],
       62, true
WHERE NOT EXISTS (SELECT 1 FROM faq_items WHERE question = '¿Tienen patacones?');

-- El menú infantil ahora dice qué hay y cuánto cuesta
UPDATE faq_items
SET answer = 'Sí 🍟 para los más pequeños tenemos *Nuggets* de pollo con papa francesa ($15.000). ' ||
             'También gustan mucho las *Salchipapas* ($15.000).',
    keywords = array_append(keywords, 'nuggets')
WHERE question = '¿Tienen menú infantil?' AND answer = 'Sí, tenemos menú infantil para los más pequeños 🍟';

-- "¿cuánto vale el chicharrón?" ya tiene su propia FAQ con el precio
UPDATE faq_items
SET keywords = array_remove(array_remove(keywords, 'cuanto cuesta el chicharron'), 'cuanto vale el chicharron')
WHERE question = '¿Cuánto valen los platos del menú?';

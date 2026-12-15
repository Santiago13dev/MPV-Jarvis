-- V41 — Datos confirmados por el restaurante (2026-12-15):
--   • La comida se va acabando hacia las 5:00 PM todos los días que abrimos.
--   • Bebidas: jugos naturales, limonada, gaseosas, agua, cerveza, coctelería y trago. No hay pescados ni mariscos.
--   • Atienden durante toda la temporada de fin de año.
--   • Instagram y TikTok: @benditochicharron1.
-- Las preguntas de empleo y "¿están abiertos hoy?" se resuelven en código (MessageProcessingService).

UPDATE faq_items
SET answer = 'Atendemos desde las 11:30 AM hasta agotar existencias. La comida normalmente se va acabando ' ||
             'hacia las *5:00 PM*, así que te recomendamos venir temprano 🙌'
WHERE question = '¿A qué hora cierran?';

UPDATE faq_items
SET answer = 'Atendemos sábados, domingos y lunes festivos desde las 11:30 AM hasta agotar existencias: ' ||
             'la comida se va acabando hacia las 5:00 PM. Las reservas normales son sábados y lunes festivos; ' ||
             'el espacio VIP también abre los domingos. 🕐'
WHERE question = '¿Cuál es el horario de atención?';

INSERT INTO faq_items (question, answer, keywords, priority, is_active)
SELECT '¿Hasta qué hora hay comida?',
       'Abrimos desde las 11:30 AM y la comida se va acabando hacia las *5:00 PM* 🍖 ' ||
       'Si vienes después de esa hora puede que ya no haya de todo. ¡Te recomendamos venir temprano!',
       ARRAY['hasta que hora hay comida', 'se acaba la comida', 'a que hora se acaba', 'todavia hay comida',
             'aun hay comida', 'hay comida todavia', 'alcanzo a llegar', 'hasta que horas atienden',
             'hasta que hora atienden', 'agotar existencias'],
       88, true
WHERE NOT EXISTS (SELECT 1 FROM faq_items WHERE question = '¿Hasta qué hora hay comida?');

UPDATE faq_items
SET answer = 'Para tomar tenemos 🥤' || E'\n' ||
             '• Jugos naturales y limonada' || E'\n' ||
             '• Gaseosas y agua' || E'\n' ||
             '• Cerveza 🍺, coctelería y trago' || E'\n' ||
             'Y el tinto es por cortesía de la casa ☕',
    keywords = ARRAY['bebidas', 'que bebidas', 'que tienen de tomar', 'para tomar', 'algo de tomar',
                     'que venden de tomar', 'cerveza', 'cervezas', 'cocteleria', 'cocteles', 'coctel',
                     'venden trago', 'tienen trago', 'venden cerveza', 'tienen cerveza', 'hay cerveza',
                     'jugo', 'jugos', 'jugos naturales', 'limonada', 'limonadas', 'gaseosa', 'gaseosas',
                     'tienen agua', 'venden agua', 'agua en botella'],
    priority = 68
WHERE question = '¿Qué bebidas tienen?'
  AND answer LIKE 'Tenemos licores, cócteles y cerveza%';

INSERT INTO faq_items (question, answer, keywords, priority, is_active)
SELECT '¿Tienen pescado o mariscos?',
       'No, no manejamos pescados ni mariscos. Somos especialistas en chicharrón y cerdo 🐷, ' ||
       'y también tenemos pollo y carne de res.',
       ARRAY['pescado', 'pescados', 'marisco', 'mariscos', 'mojarra', 'trucha',
             'salmon', 'comida de mar', 'tilapia'],
       66, true
WHERE NOT EXISTS (SELECT 1 FROM faq_items WHERE question = '¿Tienen pescado o mariscos?');

INSERT INTO faq_items (question, answer, keywords, priority, is_active)
SELECT '¿Abren en Navidad y fin de año?',
       '¡Sí! 🎄 Estamos atendiendo durante toda la temporada de fin de año: sábados, domingos y lunes ' ||
       'festivos desde las 11:30 AM. Si quieres venir un día distinto (24, 25 o 31 de diciembre, 1 de enero), ' ||
       'escribe *encargado* y te confirma.',
       ARRAY['navidad', 'fin de año', 'fin de ano', 'año nuevo', 'ano nuevo', '24 de diciembre',
             '25 de diciembre', '31 de diciembre', '1 de enero', 'primero de enero', 'fiestas de fin', 'diciembre abren'],
       70, true
WHERE NOT EXISTS (SELECT 1 FROM faq_items WHERE question = '¿Abren en Navidad y fin de año?');

INSERT INTO faq_items (question, answer, keywords, priority, is_active)
SELECT '¿Tienen Instagram o TikTok?',
       '¡Sí! Síguenos 📲' || E'\n' ||
       '• Instagram: *@benditochicharron1* — instagram.com/benditochicharron1' || E'\n' ||
       '• TikTok: *@benditochicharron1* — tiktok.com/@benditochicharron1',
       ARRAY['el instagram', 'su instagram', 'en instagram', 'tienen instagram', 'instagram de', 'tiktok', 'tik tok',
             'redes sociales', 'sus redes', 'las redes'],
       70, true
WHERE NOT EXISTS (SELECT 1 FROM faq_items WHERE question = '¿Tienen Instagram o TikTok?');

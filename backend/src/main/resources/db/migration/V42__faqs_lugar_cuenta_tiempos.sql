-- V42 — Más datos confirmados por el restaurante (2026-12-15):
--   platos en ~10 min, no cobran servicio, se puede dividir la cuenta, no cobran entrada (algunos domingos
--   hay músicos), bastante zona cubierta, se puede fumar, a veces hay fila (llegar temprano o reservar).
-- Cómo llegar en bus va en el mensaje de ubicación (MessageProcessingService) y los precios mandan el PDF.

-- "demora" se refería a la comida casi siempre; la tolerancia de la reserva sigue con sus otras palabras
UPDATE faq_items SET keywords = array_remove(keywords, 'demora')
WHERE question = '¿Cuánto tiempo puedo esperar?';

INSERT INTO faq_items (question, answer, keywords, priority, is_active)
SELECT '¿Cuánto se demoran los platos?',
       'Los platos salen rápido: más o menos en *10 minutos* ⏱️',
       ARRAY['cuanto se demora', 'cuanto se demoran', 'se demora la comida', 'demora la comida', 'demoran los platos',
             'se demoran mucho', 'tarda la comida', 'tardan en servir',
             'rapido la comida', 'demoran en traer'],
       72, true
WHERE NOT EXISTS (SELECT 1 FROM faq_items WHERE question = '¿Cuánto se demoran los platos?');

INSERT INTO faq_items (question, answer, keywords, priority, is_active)
SELECT '¿Cobran servicio o propina?',
       'No, no cobramos servicio. La propina es voluntaria 🙌',
       ARRAY['cobran servicio', 'cobran el servicio', 'servicio incluido', 'incluye servicio', 'incluyen el servicio',
             'cobran propina', 'propina incluida', 'incluye propina', 'propina obligatoria', 'diez por ciento'],
       70, true
WHERE NOT EXISTS (SELECT 1 FROM faq_items WHERE question = '¿Cobran servicio o propina?');

INSERT INTO faq_items (question, answer, keywords, priority, is_active)
SELECT '¿Se puede dividir la cuenta?',
       'Sí, se puede dividir la cuenta 👍 Solo avísale al mesero cómo la quieren pagar.',
       ARRAY['dividir la cuenta', 'cuenta dividida', 'dividir cuenta', 'pagar por separado', 'separar la cuenta',
             'cuentas separadas', 'cada uno paga', 'pagar cada uno', 'partir la cuenta'],
       70, true
WHERE NOT EXISTS (SELECT 1 FROM faq_items WHERE question = '¿Se puede dividir la cuenta?');

INSERT INTO faq_items (question, answer, keywords, priority, is_active)
SELECT '¿Cobran entrada?',
       'No cobramos entrada 🙌 Algunos domingos vienen músicos en vivo y tampoco se cobra.',
       ARRAY['cobran entrada', 'cobran la entrada', 'cover', 'cuesta la entrada', 'vale la entrada',
             'valor de la entrada', 'pagar entrada', 'hay que pagar entrada', 'entrada gratis', 'entrada libre'],
       72, true
WHERE NOT EXISTS (SELECT 1 FROM faq_items WHERE question = '¿Cobran entrada?');

INSERT INTO faq_items (question, answer, keywords, priority, is_active)
SELECT '¿Tienen zona cubierta si llueve?',
       'Sí ☔ tenemos bastante zona cubierta, así que puedes venir tranquilo aunque llueva.',
       ARRAY['llueve', 'lluvia', 'si llueve', 'esta lloviendo', 'zona cubierta', 'techo', 'techado', 'cubierto',
             'al aire libre', 'bajo techo', 'se mojan'],
       70, true
WHERE NOT EXISTS (SELECT 1 FROM faq_items WHERE question = '¿Tienen zona cubierta si llueve?');

INSERT INTO faq_items (question, answer, keywords, priority, is_active)
SELECT '¿Se puede fumar?',
       'Sí, se puede fumar 🚬',
       ARRAY['fumar', 'fumadores', 'cigarrillo', 'cigarro', 'vapear', 'vape', 'zona de fumadores', 'se puede fumar'],
       66, true
WHERE NOT EXISTS (SELECT 1 FROM faq_items WHERE question = '¿Se puede fumar?');

INSERT INTO faq_items (question, answer, keywords, priority, is_active)
SELECT '¿Hay mucha fila?',
       'A veces sí, sobre todo los fines de semana 🙌 Te recomendamos llegar temprano (abrimos a las 11:30 AM) ' ||
       'o reservar: las reservas son los sábados y lunes festivos. Escribe *quiero reservar* y te ayudo.',
       ARRAY['fila', 'filas', 'mucha gente', 'se llena', 'muy lleno', 'esta lleno', 'hay que esperar mucho',
             'hay que hacer fila', 'congestionado'],
       70, true
WHERE NOT EXISTS (SELECT 1 FROM faq_items WHERE question = '¿Hay mucha fila?');

UPDATE faq_items
SET answer = '¡Claro! Escribe *precios* o *menú* y te mando la carta con los precios 🍽️'
WHERE question = '¿Cuánto valen los platos del menú?'
  AND answer = 'Los precios están en el menú 🍽️. Escribe *menú* y te lo envío en PDF por aquí.';

-- Zona para niños: sí hay parque adaptado y se deslizan en plástico por la montaña.
-- (La FAQ de identidad "¿Son los del restaurante del tobogán de colores?" sigue igual: es otro restaurante.)
UPDATE faq_items
SET question = '¿Tienen zona de juegos para niños?',
    answer   = '¡Sí! 🧒 Tenemos un parque adaptado para que los niños jueguen, y desde *la montaña del ' ||
               'Bendito Chicharrón* se pueden deslizar en un plástico, ¡se divierten muchísimo! 🛝 ' ||
               'Además hay lugares bonitos para tomarse fotos 📸',
    keywords = ARRAY['zona de juegos', 'zona de niños', 'zona infantil', 'juegos', 'parque infantil',
                     'juegos para niños', 'parque para niños', 'donde jueguen', 'para que jueguen',
                     'deslizar', 'deslizarse', 'se deslizan', 'deslizadero', 'resbaladero', 'plastico',
                     'que hacer con los niños', 'entretener a los niños', 'actividades para niños'],
    priority = 68
WHERE question = '¿Tienen tobogán o zona de juegos?';

INSERT INTO faq_items (question, answer, keywords, priority, is_active)
SELECT '¿Hay lugares para tomar fotos?',
       '¡Sí! 📸 Hay varios lugares bonitos para tomarse fotos, y desde la montaña la vista es lo máximo.',
       ARRAY['tomar fotos', 'tomarse fotos', 'tomarnos fotos', 'lugares para fotos', 'sitios para fotos',
             'sitio para fotos', 'lugar para fotos', 'fotos bonitas', 'para las fotos', 'instagrameable'],
       64, true
WHERE NOT EXISTS (SELECT 1 FROM faq_items WHERE question = '¿Hay lugares para tomar fotos?');

-- Identidad: muy claro que NO somos el restaurante del tobogán de colores
UPDATE faq_items
SET answer = 'No, *no somos el restaurante del tobogán de colores* 🙏 Ese es otro lugar, no tiene nada que ver ' ||
             'con nosotros. Nosotros somos *La Montaña del Bendito Chicharrón*, en Sibaté: chicharrón y comida ' ||
             'tradicional colombiana. Si quieres, escribe *ubicación* y te envío el pin exacto para que no te pierdas 📍',
    keywords = ARRAY['tobogan','tobogán','tobogan de colores','tobogán de colores','restaurante del tobogan',
                     'el del tobogan','los del tobogan','rodadero','rodadero de colores','resbaladero de colores',
                     'otro restaurante','no son ustedes'],
    priority = 95
WHERE question = '¿Son los del restaurante del tobogán de colores?';

INSERT INTO faq_items (question, answer, keywords, priority, is_active)
SELECT '¿Atienden en la noche?',
       'En la noche no atendemos ningún día 🌙 Abrimos sábados, domingos y lunes festivos desde las 11:30 AM, ' ||
       'y la comida se va acabando hacia las 5:00 PM. ¡Te esperamos de día! 🐷',
       ARRAY['en la noche', 'de noche', 'por la noche', 'esta noche', 'abren de noche', 'atienden de noche',
             'horario nocturno', 'nocturno', 'cenar', 'para cenar', 'abren tarde', 'hasta tarde'],
       78, true
WHERE NOT EXISTS (SELECT 1 FROM faq_items WHERE question = '¿Atienden en la noche?');

UPDATE faq_items
SET keywords = keywords || ARRAY['prepagos','prepago','scort','escort','escorts','putas','servicio de damas'],
    answer = 'No, en *La Montaña del Bendito Chicharrón* no hay servicio de chicas ni nada parecido. ' ||
             'Somos un restaurante familiar de chicharrón y comida tradicional 🐷, abierto solo de día. ' ||
             '¿En qué más te puedo ayudar?'
WHERE question = '¿Tienen chicas o servicio de acompañantes?';

INSERT INTO faq_items (question, answer, keywords, priority, is_active)
SELECT '¿Tienen promociones o descuentos?',
       'A veces tenemos promociones y descuentos 🙌 En nuestras redes sociales puedes ver las promociones, ' ||
       'eventos, descuentos y demás: búscanos como *@benditochicharron1* en Instagram ' ||
       '(instagram.com/benditochicharron1) y TikTok (tiktok.com/@benditochicharron1) 📲',
       ARRAY['promocion', 'promociones', 'promo', 'promos', 'descuento', 'descuentos', 'tienen ofertas',
             'hay ofertas', 'alguna oferta', '2x1', 'dos por uno', 'rebaja', 'rebajas', 'hay eventos',
             'proximos eventos', 'que eventos hay'],
       74, true
WHERE NOT EXISTS (SELECT 1 FROM faq_items WHERE question = '¿Tienen promociones o descuentos?');

INSERT INTO faq_items (question, answer, keywords, priority, is_active)
SELECT '¿Venden bonos de regalo?',
       'Por ahora no manejamos bonos ni tarjetas de regalo 🙏 Pero puedes traer a esa persona especial ' ||
       'y reservar por aquí: escribe *quiero reservar* 🐷',
       ARRAY['bono', 'bonos', 'bono de regalo', 'bonos de regalo', 'tarjeta de regalo', 'tarjetas de regalo',
             'gift card', 'giftcard', 'bono regalo', 'certificado de regalo'],
       72, true
WHERE NOT EXISTS (SELECT 1 FROM faq_items WHERE question = '¿Venden bonos de regalo?');

-- Enlace directo "Escribir una reseña" de Google (Place ID ChIJ80YWPwALP44Rs8Fz5aHh-aU, verificado en Maps).
-- Solo si nadie lo ha configurado desde el panel.
UPDATE business_config
SET google_review_url = 'https://search.google.com/local/writereview?placeid=ChIJ80YWPwALP44Rs8Fz5aHh-aU'
WHERE google_review_url IS NULL OR google_review_url = '';

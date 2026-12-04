-- V21 — FAQs de identidad del restaurante y preguntas frecuentes que faltaban.
-- Contexto: los clientes confunden el negocio con "el restaurante del tobogán de colores".
-- Todas las inserciones son condicionales (NOT EXISTS) para no duplicar en producción.

-- ── Identidad: no somos el restaurante del tobogán de colores ──────────────
INSERT INTO faq_items (question, answer, keywords, priority, is_active)
SELECT '¿Son los del restaurante del tobogán de colores?',
       'No, no somos ese restaurante 🙂. Nosotros somos *La Montaña del Bendito Chicharrón*: ' ||
       'chicharrón y comida tradicional colombiana en Sibaté, Cundinamarca. ' ||
       'Si quieres, te envío nuestra ubicación exacta 📍',
       ARRAY['tobogan', 'tobogán', 'tobogan de colores', 'restaurante del tobogan',
             'otro restaurante', 'no son ustedes'],
       95, true
WHERE NOT EXISTS (SELECT 1 FROM faq_items WHERE question = '¿Son los del restaurante del tobogán de colores?');

INSERT INTO faq_items (question, answer, keywords, priority, is_active)
SELECT '¿Tienen tobogán o zona de juegos?',
       'No contamos con tobogán ni zona de juegos. Somos un restaurante de chicharrón y ' ||
       'comida tradicional colombiana en Sibaté. ¡Te esperamos con la familia! 🐷',
       ARRAY['tobogan', 'tobogán', 'zona de juegos', 'juegos', 'parque infantil', 'juegos para niños'],
       58, true
WHERE NOT EXISTS (SELECT 1 FROM faq_items WHERE question = '¿Tienen tobogán o zona de juegos?');

-- ── Ubicación ──────────────────────────────────────────────────────────────
INSERT INTO faq_items (question, answer, keywords, priority, is_active)
SELECT '¿Dónde están ubicados?',
       'Estamos en Sibaté, Cundinamarca 📍. Escribe *ubicación* y te envío el pin exacto ' ||
       'para que llegues fácil.',
       ARRAY['ubicados', 'donde quedan', 'donde estan', 'direccion', 'dirección',
             'como llego', 'donde es', 'donde esta el restaurante'],
       88, true
WHERE NOT EXISTS (SELECT 1 FROM faq_items WHERE question = '¿Dónde están ubicados?');

-- ── Reservas: ¿hace falta reservar? ───────────────────────────────────────
INSERT INTO faq_items (question, answer, keywords, priority, is_active)
SELECT '¿Necesito reservar o puedo llegar sin reserva?',
       'Puedes llegar sin reserva, pero la mesa queda sujeta a disponibilidad. Si reservas por ' ||
       'aquí te guardamos el espacio y la mesa se mantiene 15 minutos ⏳',
       ARRAY['sin reserva', 'sin reservar', 'necesito reservar', 'tengo que reservar',
             'hay que reservar', 'reserva obligatoria', 'sin cita', 'llegar sin reserva'],
       86, true
WHERE NOT EXISTS (SELECT 1 FROM faq_items WHERE question = '¿Necesito reservar o puedo llegar sin reserva?');

INSERT INTO faq_items (question, answer, keywords, priority, is_active)
SELECT '¿Cuánto cuesta una reserva normal?',
       'La reserva normal no tiene costo por guardar el espacio. La celebración (decoración y ' ||
       'postre) es aparte: $40.000 para 1 homenajeado y $10.000 por cada homenajeado adicional. ' ||
       'El sistema te muestra el total antes de confirmar 😊',
       ARRAY['cuanto cuesta reservar', 'cuesta la reserva', 'precio de la reserva',
             'valor de la reserva', 'tarifa', 'cobran por reservar', 'cuanto vale reservar'],
       84, true
WHERE NOT EXISTS (SELECT 1 FROM faq_items WHERE question = '¿Cuánto cuesta una reserva normal?');

INSERT INTO faq_items (question, answer, keywords, priority, is_active)
SELECT '¿Qué incluye la celebración?',
       'El paquete de celebración incluye decoración y postre: $40.000 para 1 homenajeado y ' ||
       '$10.000 por cada homenajeado adicional 🎉. Dime fecha, hora y personas y te lo dejo listo.',
       ARRAY['incluye la celebracion', 'paquete de celebracion', 'que incluye', 'decoracion',
             'decoración', 'postre', 'homenajeado', 'homenajeados'],
       83, true
WHERE NOT EXISTS (SELECT 1 FROM faq_items WHERE question = '¿Qué incluye la celebración?');

INSERT INTO faq_items (question, answer, keywords, priority, is_active)
SELECT '¿Puedo celebrar un grado o un baby shower?',
       '¡Sí! Puedes celebrar grado, baby shower, cumpleaños, bautizo y primera comunión. ' ||
       'Cuéntame la fecha, la hora y el número de personas y te ayudo con la reserva 🎉',
       ARRAY['grado', 'grados', 'baby shower', 'babyshower', 'bautizo',
             'primera comunion', 'primera comunión'],
       72, true
WHERE NOT EXISTS (SELECT 1 FROM faq_items WHERE question = '¿Puedo celebrar un grado o un baby shower?');

INSERT INTO faq_items (question, answer, keywords, priority, is_active)
SELECT '¿Hacen eventos privados?',
       'Para eventos privados contamos con el espacio VIP (solo uno por día). Cuéntame la fecha, ' ||
       'la hora y cuántas personas son, y revisamos disponibilidad.',
       ARRAY['evento privado', 'eventos privados', 'evento', 'reunion', 'reunión', 'privado'],
       66, true
WHERE NOT EXISTS (SELECT 1 FROM faq_items WHERE question = '¿Hacen eventos privados?');

-- ── Menú y precios de la comida ───────────────────────────────────────────
INSERT INTO faq_items (question, answer, keywords, priority, is_active)
SELECT '¿Cuánto valen los platos del menú?',
       'Los precios están en el menú 🍽️. Escribe *menú* y te lo envío en PDF por aquí.',
       ARRAY['precios', 'precio del menu', 'precios del menu', 'cuanto cuesta el chicharron',
             'cuanto vale el chicharron', 'cuanto cuesta la comida', 'carta'],
       70, true
WHERE NOT EXISTS (SELECT 1 FROM faq_items WHERE question = '¿Cuánto valen los platos del menú?');

-- ── Familia y niños ───────────────────────────────────────────────────────
INSERT INTO faq_items (question, answer, keywords, priority, is_active)
SELECT '¿Puedo ir con niños?',
       '¡Claro! Somos un restaurante familiar: puedes venir con niños sin problema 😊',
       ARRAY['con niños', 'niños', 'ninos', 'familia', 'familiar', 'ir con bebe', 'bebes'],
       64, true
WHERE NOT EXISTS (SELECT 1 FROM faq_items WHERE question = '¿Puedo ir con niños?');

INSERT INTO faq_items (question, answer, keywords, priority, is_active)
SELECT '¿Tienen sillas para bebés?',
       'Sí, contamos con sillas para bebés. Avísame al reservar para tenerla lista 👶',
       ARRAY['silla para bebe', 'sillas para bebes', 'silla de bebe', 'periquera'],
       60, true
WHERE NOT EXISTS (SELECT 1 FROM faq_items WHERE question = '¿Tienen sillas para bebés?');

INSERT INTO faq_items (question, answer, keywords, priority, is_active)
SELECT '¿Tienen menú infantil?',
       'Sí, tenemos menú infantil para los más pequeños 🍟',
       ARRAY['menu infantil', 'menú infantil', 'comida para niños', 'plato para niños'],
       60, true
WHERE NOT EXISTS (SELECT 1 FROM faq_items WHERE question = '¿Tienen menú infantil?');

-- ── Para llevar, torta propia y vegetarianos ──────────────────────────────
INSERT INTO faq_items (question, answer, keywords, priority, is_active)
SELECT '¿Venden comida para llevar?',
       'No, la atención es solo en el restaurante: no manejamos para llevar ni domicilios.',
       ARRAY['para llevar', 'comida para llevar', 'empacado', 'para recoger'],
       62, true
WHERE NOT EXISTS (SELECT 1 FROM faq_items WHERE question = '¿Venden comida para llevar?');

INSERT INTO faq_items (question, answer, keywords, priority, is_active)
SELECT '¿Puedo llevar mi propia torta?',
       'Sí, puedes llevar tu torta 🎂. El paquete de decoración y postre ($40.000 para 1 ' ||
       'homenajeado y $10.000 por cada adicional) es opcional y se suma aparte.',
       ARRAY['llevar torta', 'mi torta', 'torta propia', 'ponque', 'traer torta', 'torta'],
       66, true
WHERE NOT EXISTS (SELECT 1 FROM faq_items WHERE question = '¿Puedo llevar mi propia torta?');

INSERT INTO faq_items (question, answer, keywords, priority, is_active)
SELECT '¿Tienen opciones vegetarianas?',
       'Nuestro menú es de chicharrón y comida tradicional colombiana, no tenemos opciones ' ||
       'vegetarianas.',
       ARRAY['vegetariano', 'vegetarianos', 'vegetariana', 'vegano', 'vegana', 'sin carne'],
       62, true
WHERE NOT EXISTS (SELECT 1 FROM faq_items WHERE question = '¿Tienen opciones vegetarianas?');

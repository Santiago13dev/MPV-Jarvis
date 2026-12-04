-- V27 — Ajustes de matching de FAQs detectados en pruebas reales (2026-11-28).
-- 1) Parqueadero: "¿es gratis o se paga?" caía en "¿Tienen parqueadero?".
-- 2) "rodadero de colores" (variante de "tobogán") no matcheaba la FAQ de identidad.
-- 3) "¿ustedes son el Bendito Chicharrón?" caía en "¿Tienen chicharrón?".
-- 4) "¿qué más ofrecen?" caía a la IA (que decía "te lo envío" sin enviar nada).

-- 1) Parqueadero gratis / se paga
UPDATE faq_items
SET keywords = ARRAY['cobran parqueadero','cobran el parqueadero','costo parqueadero','parqueadero gratis',
                     'cuanto cuesta el parqueadero','propina','cobro parqueadero','parqueadero publico',
                     'gratis','se paga','gratis o se paga']
WHERE question = '¿Cobran el parqueadero?';

-- 2) "rodadero de colores" como variante de "tobogán"
UPDATE faq_items
SET keywords = ARRAY['tobogan','tobogán','tobogan de colores','restaurante del tobogan',
                     'rodadero','rodadero de colores','otro restaurante','no son ustedes']
WHERE question = '¿Son los del restaurante del tobogán de colores?';

-- 3) "¿ustedes son el Bendito Chicharrón?" → identidad del restaurante
UPDATE faq_items
SET keywords = ARRAY['nombre del restaurante','como se llama el restaurante','bendito',
                     'bendito chicharron','ustedes son bendito','quienes son','que restaurante son'],
    priority = 75
WHERE question = '¿Cómo se llama el restaurante?';

-- 4) "¿qué más ofrecen?" → comida que ofrecen (en vez de caer a la IA)
UPDATE faq_items
SET keywords = ARRAY['tipo de comida','que comida venden','comida colombiana','comida tipica','comida tradicional',
                     'que ofrecen','que mas ofrecen','que mas tienen','que comida tienen','que platos tienen'],
    answer = 'Somos un restaurante colombiano de chicharrón y comida tradicional. Tenemos chicharrón ' ||
             'certificado, churrasco calentano y tinto por cortesía. ¿Quieres que te envíe el menú? 🍽️'
WHERE question = '¿Qué tipo de comida venden?';

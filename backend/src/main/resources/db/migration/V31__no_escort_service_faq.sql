-- V31 — FAQ: negar cualquier "servicio de chicas" o similar (restaurante familiar).

INSERT INTO faq_items (question, answer, keywords, priority, is_active)
SELECT '¿Tienen chicas o servicio de acompañantes?',
       'No, en *La Montaña del Bendito Chicharrón* no hay servicio de chicas ni nada parecido. ' ||
       'Somos un restaurante familiar de chicharrón y comida tradicional 🐷. ¿En qué más te puedo ayudar?',
       ARRAY['chicas','chica','acompañantes','acompañante','acompanantes','acompanante',
             'servicio de chicas','damas de compañía','damas de compania','masajes','masaje',
             'servicios especiales','servicio especial','servicio adicional'],
       88, true
WHERE NOT EXISTS (SELECT 1 FROM faq_items WHERE question = '¿Tienen chicas o servicio de acompañantes?');

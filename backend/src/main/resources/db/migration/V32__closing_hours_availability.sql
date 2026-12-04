-- V32 — La respuesta de "¿A qué hora cierran?" aclara que está sujeto a disponibilidad
-- (el restaurante atiende hasta agotar existencias, no tiene hora fija de cierre).

UPDATE faq_items
SET answer = 'No tenemos hora fija de cierre: atendemos hasta agotar existencias (sujeto a disponibilidad). ' ||
             'Te recomendamos llegar desde las 11:30 AM.'
WHERE question = '¿A qué hora cierran?';

UPDATE faq_items
SET answer = 'Atendemos sábados, domingos y lunes festivos desde las 11:30 AM hasta agotar existencias ' ||
             '(sujeto a disponibilidad). Las reservas normales son sábados y lunes festivos; el espacio VIP ' ||
             'también abre los domingos. 🕐'
WHERE question = '¿Cuál es el horario de atención?';

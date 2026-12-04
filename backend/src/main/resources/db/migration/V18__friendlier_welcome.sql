-- V18 — Saludo de bienvenida más cálido y claro. La ubicación llega justo después del saludo.
-- Solo reemplaza el saludo por defecto de V14; no pisa un saludo personalizado.

UPDATE business_config
SET welcome_message = '¡Hola! 👋 Bienvenido a *La Montaña del Bendito Chicharrón* 🐷🔥' || E'\n\n' ||
                      'Qué gusto tenerte por aquí. Estamos en Sibaté, Cundinamarca 📍 (te envío la ubicación justo después de este mensaje).' || E'\n\n' ||
                      'Puedo ayudarte con:' || E'\n' ||
                      '📅 *Reservas*: normal (sábados y lunes festivos) o VIP privado (sábados, domingos y lunes festivos)' || E'\n' ||
                      '🍖 *Menú*: escribe *menú* y te lo envío en PDF' || E'\n' ||
                      '❓ *Preguntas*: horarios, pagos, mascotas, parqueadero y más' || E'\n\n' ||
                      '¿En qué te puedo ayudar hoy? 😊'
WHERE welcome_message LIKE '¡Hola! 👋 Bienvenido a *La Montaña%';

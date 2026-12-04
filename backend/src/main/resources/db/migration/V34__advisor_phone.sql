-- V34 — Número del asesor (Llave / Roberto Ruiz): V7 dejó el número anterior.
-- Idempotente: solo corrige el valor viejo o nulo, no pisa un cambio manual posterior.

UPDATE business_config SET admin_phone = '573142617362'
WHERE admin_phone = '573123197433' OR admin_phone IS NULL;

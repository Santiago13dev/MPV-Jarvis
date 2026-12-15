# AGENTS.md — WhatsApp MVP Project Context

## Architecture Overview

```
Angular (4200) → Nginx (80) → Spring Boot (8080) → PostgreSQL (5432)
                                    ↕
                            Node.js WhatsApp Service (3001) ←→ Baileys ←→ WhatsApp API
```

- **Docker Compose project name**: `whatsapp-MVP`
- **Containers**: `wamvp_whatsapp`, `wamvp_backend`, `wamvp_frontend`, `wamvp_postgres`, `wamvp_nginx`
- **Docker volume**: `wa_sessions:/app/sessions` (persists WhatsApp credentials)
- **Bot phone number**: `573123197433`
- **Client phone**: `48301856550957` (Santiago, sends from WhatsApp Web → produces `remoteJid: 48301856550957@lid`)
- **VPS**: Hostinger `187.4.214.2`, dominio **https://benditochicharron.tech** (HTTPS Let's Encrypt), path `/opt/MPV-Jarvis`
- **Repository**: `https://github.com/Santiago13dev/MPV-Jarvis`

---

## Modo sin QR: Twilio WhatsApp (Sandbox)

Alternativa a Baileys para probar el bot **sin escanear QR ni vincular un dispositivo**: el cliente
(uno mismo) escribe desde su WhatsApp normal al número del Sandbox de Twilio y el bot responde ahí.
No requiere otro celular ni la cámara.

**Cómo funciona**

- Entrante: Twilio hace `POST` form-urlencoded a `https://<url-pública>/webhook/twilio`
  (`whatsapp-service/src/routes/twilio.routes.js`) → descarga el adjunto si es imagen/PDF → reenvía al
  backend en `/api/webhook/message` con `remoteJid = <phone>@s.whatsapp.net`.
- Saliente: `message.routes.js` usa `src/whatsapp/provider.js`, que elige `client.js` (Baileys) o
  `twilio.client.js` según `WA_PROVIDER`. El backend no cambia.
- `/session/status` responde `CONNECTED` sin QR; `/session/reset` es no-op.

**Variables (`WA_PROVIDER=twilio`)**

```
TWILIO_ACCOUNT_SID=AC...
TWILIO_AUTH_TOKEN=...
TWILIO_WHATSAPP_FROM=whatsapp:+14155238886
TWILIO_PUBLIC_URL=            # URL exacta del webhook (solo si se valida firma)
TWILIO_VALIDATE_SIGNATURE=false
```

**Puesta en marcha (una vez)**

1. Cuenta gratis en twilio.com → Console → Messaging → Try it out → Send a WhatsApp message (Sandbox).
2. Desde el WhatsApp propio enviar al `+1 415 523 8886`: `join <código>`.
3. En “When a message comes in”: `https://<url>/webhook/twilio` (POST).
4. `bash scripts/dev-twilio.sh` levanta el servicio en `:3001` y abre un túnel `trycloudflare.com`
   (la URL cambia en cada arranque → actualizarla en Twilio).

**Límites**: cuenta trial solo envía a números que se unieron al sandbox y antepone “Sent from your
Twilio trial account”; los adjuntos solo se aceptan como comprobante (JPEG/PNG/WebP/PDF ≤ 8 MB).
Las encuestas (`/messages/send/poll`) y la ubicación se degradan a texto enlace.

---

## Current State (What Works)

### QR Reset Flow
- `POST /api/whatsapp/reset` (Spring Boot) → `POST /session/reset` (Node.js)
- Deletes `sessions/` folder, closes socket, reconnects with fresh QR
- Angular has "Reiniciar sesión" button in `whatsapp-status.component.ts`

### Message Pipeline (MessageProcessingService.java)

Pipeline order (two phases: DB work under per-phone lock, external calls outside it):
1. Dedup by `waMessageId`, get/create contact, get/create conversation
2. Rate limit check
3. Persist inbound message
4. `HUMAN_TAKEOVER` check → skip automation
5. **5.45**: `HUMAN_TRANSFER_OFFERED` → client "sí"/"no" executes/declines the transfer
6. **5.5**: Image/PDF → payment receipt (`ReservationConversationService.handleReceipt`)
7. **5.55**: Human-transfer keywords → `discardDraft()` + transfer (BEFORE the reservation engine)
8. **5.6**: **Reservation engine** (`ReservationConversationService.handleText`) → create/query/modify/cancel. Returns `REPLY` (answered, stop), `QUESTION_WITH_REMINDER` (answered mid-flow, draft kept) or `NOT_HANDLED` (continue)
9. **5.62/5.65**: Location / menu-PDF requests
10. Text-only filter (other media → human)
11. **7A**: Keyword rules (`KeywordMatchingService`)
12. **7B**: FAQ matching (`FaqMatchingService`)
13. **6**: Welcome message — `business_config.welcome_message` (**V18**), sent when the message is a
    greeting (`hola`, `buenas…`) **or** it's still the contact's first message, as long as it is not a
    question (`looksLikeQuestion()`); a question goes to AI instead of returning the greeting. Location
    is sent right after. Returning contacts get the same configured greeting (the old hardcoded
    "¡Hola de nuevo!" was removed).
14. **8.5**: Timeout → transfer to human (skipped on the first message)
15. **9**: AI fallback (OpenAI/Groq)

Key: the reservation engine and FAQs/keywords run **24/7**. The old business-hours gate (step 8) is commented out — AI works 24/7 too. Message sending happens OUTSIDE the lock with a configurable human delay (`app.outbound.delay-min-ms` / `delay-max-ms`, default 5-10s; local `.env` uses 0-200ms) and max 3 concurrent sends.
The human delay runs **before** taking the global send slot (`RateLimitService.acquireOutbound`), so the
slot is held only during the HTTP call; before 2026-12-14 the 5–10 s wait happened inside the slot and the
whole bot was capped at ~24 replies/min.

**Concurrency (2026-12-14)**: `WebhookController` no longer spawns a `new Thread` per message. It calls
`PerContactTaskQueue.submit(phone, task)`: a fixed pool of 32 threads with one chained `CompletableFuture`
per contact, so messages from the same customer are processed strictly in order and different customers
run in parallel. The per-phone lock in `MessageProcessingService` is kept (no longer removed in `finally`,
which caused a race where two threads got different locks for the same phone).

### @lid JID Fix
- `sendAndPersistResponse()` now uses `remoteJid` (full JID) instead of `phone + @s.whatsapp.net`
- `@lid` JIDs are used for send-back (not converted to `@s.whatsapp.net`)
- WhatsApp Service Client `post()` uses `.block()` instead of `.subscribe()` (errors propagate)

### Reservation Engine (`application/reservation/` package)

Reemplaza al antiguo `ReservationFlowService` (respaldo: `docs/legacy/ReservationFlowService.java.bak`).
Dos capas de estado:

**A. Ciclo de vida de la reserva (`ReservationStatus`)**
```
PENDING → PAYMENT_PENDING → PAYMENT_RECEIPT_SENT → CONFIRMED → CANCELLED
             │                      │  ▲ (recibo rechazado vuelve a PAYMENT_PENDING)
             └──────────────────────┘
CONFIRMED → CANCELLED. CANCELLED/EXPIRD = terminales.
ACTIVE (consume cupo) = PENDING, PAYMENT_PENDING, PAYMENT_RECEIPT_SENT, CONFIRMED
HOLDS (expiran por `holdExpiresAt`) = PENDING, PAYMENT_PENDING
```
Transiciones validadas por `canTransitionTo()`; invalidas → excepción.

**B. Estado conversacional (`ReservationConversationService`)**
- El estado vive en la tabla **`reservation_drafts`** (UNIQUE por `conversation_id`), NO en `conversations.pending_action`
  (`pending_action` solo se usa para `HUMAN_TRANSFER_OFFERED`)
- `Mode`: `CREATE` | `MODIFY` | `CANCEL`; campo `awaiting` = qué le preguntó el bot
  (`PARTY_SIZE`, `DATE`, `TIME`, `TIME_ANY`, `NAME`, `TYPE`, `CONFIRM`, `RESERVATION`, `CHANGES`)
- TTL del borrador: 30 min de inactividad
- Devuelve `Kind`: `REPLY` (respondió y corta), `QUESTION_WITH_REMINDER` (pregunta en medio → responde y
  recuerda "sigo con tu reserva?", borrador intacto), `NOT_HANDLED` (sigue el pipeline)
- La reserva **solo se crea cuando el cliente confirma** y `ReservationService.create()` tiene éxito
  (clave de idempotencia `wa:<waMessageId>`)
- Consulta VIP suelta (`¿tienen VIP?`, `¿cuánto cuesta el VIP?`) → `GENERAL_QUESTION` con `type=VIP`:
  responde capacidad/precio (`ReservationMessages.vipInfo()`) y abre un borrador `CREATE` VIP para seguir el flujo
- VIP ocupado: si ya hay una reserva VIP activa ese día, no se ofrecen otras franjas; se responde que ya
  está reservado y se ofrece un asesor (`HUMAN_TRANSFER_OFFERED`).

**Encuesta de celebración (V13/V15)**
- Antes de confirmar el bot pregunta el **motivo** (`awaiting = CELEBRATION`, luego `BIRTHDAY_GENDER` y `HONOREES`).
  El motivo y los homenajeados se guardan en el borrador y en la reserva.
- Salida de emergencia: si el cliente responde dos veces algo que no es un motivo (un "hola", una corrección
  de hora, un "que pena"), se asume **"solo guardar el espacio"** y el flujo continúa. Contador en
  `reservation_drafts.survey_attempts` (V15); la primera vez se repite la pregunta con un texto más explícito
  (`ReservationMessages.askCelebrationRetry()`). Sin esto la conversación quedaba atrapada para siempre.
- Durante la encuesta **no se llama al LLM**: un 429 de Groq inyectaba "estoy teniendo dificultades" justo
  cuando el cliente estaba respondiendo el motivo.
- Corrección de datos fuera de la pregunta: si el cliente cambia fecha/hora/personas mientras el bot pregunta
  otra cosa, la respuesta antepone un aviso ("Listo, actualicé la hora a 1:00 PM.") — antes el cambio se
  aplicaba en silencio y el resumen salía con otro dato sin explicación.

**Fechas y horas (`DateExpressionResolver` / `TimeExpressionResolver`)**
- Horas compactas en cualquier contexto: `1230`, `100`, `1-00`, `12.30` (con o sin `a las`), además de `12:30`, `1:00 pm`.
- `sábado 30` cuando el 30 no cae sábado → **pregunta** ("El 30 de octubre cae viernes, no sábado…") en vez de
  elegir un día distinto en silencio.
- Una fecha sin año solo se pasa al año siguiente si quedó **más de 45 días atrás** ("5 de enero" dicho en
  octubre). Si pasó hace pocos días ("24 oct" dicho el 26) se responde que ya pasó; antes se agendaba sin
  avisar para dentro de un año.
- Nombres: se descartan etiquetas de formulario (`nombre de quien reserva`, `de quien`) y palabras del flujo
  (`hola`, `cumpleaños`, `reserva`). En la confirmación también se acepta un nombre suelto ("Juan Melo").

**Motor de negocio (`ReservationService` — única vía de escritura)**
- Cupo normal por slot con `pg_advisory_xact_lock`; el VIP además toma un lock por día (concurrencia segura), doble chequeo de idempotencia
- Precios (`ReservationPricing`, única fuente de verdad): NORMAL = base 0 por defecto (**solo guardar el espacio**) + paquete de celebración; VIP = valor fijo por el espacio completo ($100.000 por defecto; **un solo espacio VIP por día**, no consume cupo NORMAL). Paquete de celebración (**igual para NORMAL y VIP**): $40.000 de decoración + postre (cubre 1 homenajeado) + $10.000 por cada homenajeado adicional (`celebration_price` / `extra_honoree_price` en `restaurant_settings`). La encuesta de reserva pregunta explícitamente "¿decoración y postre? sí/no" (`A_DECORATION`) antes de los homenajeados; "no" deja la reserva en `CelebrationType.NONE`. Las opciones de número de personas de NORMAL son 1..11 + "Más de 11"; el VIP usa rangos (1 a 5 / 5 a 8 / 8 a 15).
- Crear / modificar (libera slot viejo, recalcula precio) / cancelar (soft, idempotente) / confirmar /
  recibo de pago (aceptar/rechazar) / expirar hold
- Auditoría (`reservation_audit_log`) + eventos Spring (`ReservationNotificationService`)
- Configuración admin: precios, días/horas operativos, intervalo de slots, capacidad, reglas por día/hora,
  bloqueos de fecha/slot (`RestaurantSettingsService` + `/api/reservations/configuration`)
- Calendario: sábados/domingos configurados + **lunes festivos** de Colombia (`ColombianHolidays`).
  `open_on_holiday_mondays` (default TRUE) se edita desde el dashboard; los lunes normales siguen cerrados.

**Extracción de intención/datos (`ReservationIntentExtractor`)**
- Reglas primero (gratis, cubre fechas/horas/nombres en español vía `DateExpressionResolver`/`TimeExpressionResolver`),
  luego LLM (Groq) como fallback con `enrich()`
- Intents: `CREATE_RESERVATION`, `CHECK_AVAILABILITY`, `MODIFY_RESERVATION`, `CANCEL_RESERVATION`,
  `GET_RESERVATION`, `PAYMENT_RECEIPT`, `GENERAL_QUESTION`, `NONE`

### Angular Budget Fix
- `angular.json` → `anyComponentStyle`: `maximumWarning` 6kb, `maximumError` 8kb (el dashboard de reservas y el sidebar superan los 4kb)

### Notificaciones push del dashboard (PWA)

- El dashboard se instala como app: `frontend/public/manifest.webmanifest` + iconos en
  `frontend/public/icons/` + service worker `frontend/public/sw.js` (se sirve en `/sw.js`).
  `angular.json` copia `public/**` a la raíz del build.
- **iOS 16.4+**: las notificaciones push solo funcionan si la web se agrega a la pantalla de inicio
  (Compartir → “Agregar a inicio”) y el permiso se acepta **desde la app instalada**. En una pestaña
  de Safari no aparecen; el panel muestra esa advertencia.
- Web Push estándar: VAPID + AES128GCM con `nl.martijndwars:web-push` (+ BouncyCastle y jose4j).
  Las suscripciones viven en `push_subscriptions` (V35); las expiradas (HTTP 404/410) se borran solas.
- Endpoints (requieren JWT como el resto del dashboard):
  `GET /api/push/config`, `POST /api/push/subscriptions`, `POST /api/push/unsubscribe`,
  `POST /api/push/test`.
- `MessageProcessingService` llama `PushNotificationService.notifyIncomingMessage()` en cada mensaje
  **entrante** (throttle de 8 s por conversación). El service worker no muestra nada si el dashboard
  está abierto y enfocado (el WebSocket ya actualiza la pantalla); al tocar la notificación abre
  `/conversations/{id}`.
- Llaves: `bash scripts/gen-vapid-keys.sh` → pegar `PUSH_ENABLED`, `VAPID_PUBLIC_KEY`,
  `VAPID_PRIVATE_KEY`, `VAPID_SUBJECT` en el `.env`. Son estables por despliegue: si cambian, cada
  dispositivo debe volver a activar las notificaciones desde la campana del topbar.
- UI: campana en el topbar → activar / desactivar / enviar prueba. Fallback en escritorio: si el
  navegador no tiene push activo, se usa `Notification` desde la página mientras el dashboard está abierto.
- **Alerta de sesión caída**: además de los mensajes entrantes, el webhook `session-status` dispara un
  push **"⚠️ WhatsApp desconectado"** (throttle 10 min) cuando la sesión queda en `ERROR`,
  `DISCONNECTED` (salvo cierre manual del operador) o `QR_READY` tras un 401. Así el operador se entera
  sin esperar a que un cliente lleve horas sin respuesta.

---

## Rebuild Commands (VPS)

```bash
# Backend rebuild
docker compose -f docker-compose.prod.yml build --no-cache backend
docker compose -f docker-compose.prod.yml up -d backend

# WhatsApp service rebuild
docker compose -f docker-compose.prod.yml build --no-cache whatsapp-service
docker compose -f docker-compose.prod.yml up -d whatsapp-service

# Full rebuild (safe — uses stop, not down -v)
bash scripts/deploy.sh
```

Check logs:
```bash
docker logs wamvp_backend --tail 30
docker logs wamvp_whatsapp --tail 20
```

---

## Database

### Flyway Migrations
- `V1__init_schema.sql` — contacts, conversations, messages, users, roles, faq_items, keyword_rules, business_config, business_hours
- `V2__seed_data.sql` — roles, business_config, business_hours, 3 generic FAQ items
- `V3__add_reservations.sql` — reservations table
- `V4__add_pending_action_to_conversations.sql` — `pending_action`, `pending_action_data` columns on conversations
- `V5__add_remote_jid_to_conversations.sql` — `remote_jid` column for @lid JID support
- `V6__add_is_deleted_to_conversations.sql` — soft delete support
- `V7__add_admin_phone_to_business_config.sql` — `admin_phone` column
- `V8__add_people_count_to_reservations.sql` — `people_count` on reservations
- `V9__reservation_engine.sql` — engine del módulo: `restaurant_settings` (singleton), `slot_capacity_rules`,
  `reservation_blocks`, columnas nuevas de `reservations` (type/slot/prices/hold/idempotency_key/
  reservation_number/audit), índices únicos parciales (VIP por slot en V9; V12 lo reemplaza por uno por día, idempotency key), `reservation_audit_log`,
  `reservation_receipts`, `reservation_drafts`. No destructiva.
- `V10__fix_generic_faq_seed.sql` — corrige **condicionalmente** las FAQs genéricas de V2 (horario
  “lunes a viernes 8am–6pm”, medios de pago y pedidos) y agrega 5 FAQs oficiales que faltaban
  (factura, política de cancelación, capacidad, música, espera). Si producción ya tiene una respuesta
  propia, no la toca; es segura para desplegar.
- `V11__add_holiday_mondays_setting.sql` — agrega `restaurant_settings.open_on_holiday_mondays`
  (BOOLEAN NOT NULL DEFAULT TRUE). No destructiva; permite abrir/cerrar los lunes festivos desde el dashboard.
- `V12__one_vip_per_day.sql` — reemplaza el índice único VIP por franja por uno por día (el VIP es un solo
  espacio físico). Si ya hubiera VIP activos duplicados el mismo día, omite el índice único para no romper
  el despliegue; la aplicación los sigue bloqueando con un lock por día.
- `V13__celebration_and_business_rules.sql` — encuesta de celebración (motivo, homenajeados, decoración) y
  reglas de negocio; `V14` textos del saludo/FAQs; `V15__draft_survey_attempts.sql` — contador de la salida
  de emergencia de la encuesta.
- `V16`–`V20` — textos de medios de pago (solo Llave/Nequi/transferencia para reservas, efectivo sí en el
  restaurante), saludo cálido (V18) y FAQ de "pago de reserva en efectivo" (V20).
- `V21__add_identity_and_common_faqs.sql` — 15 FAQs nuevas: identidad ("no somos el restaurante del
  tobogán de colores", no hay tobogán/zona de juegos), ubicación, ¿necesito reservar?, precio de la
  reserva normal, qué incluye la celebración, grados/baby shower, eventos privados, precios del menú,
  niños, sillas para bebés, menú infantil, para llevar, torta propia y vegetarianos. Todas condicionales
  (NOT EXISTS) → seguras en producción.
- `V22__faq_tuning_reservation_price_and_baby_chairs.sql` y `V23__faq_price_priority.sql` — ajuste del
  matching de esas FAQs (el precio de reserva le ganaba a "pago en efectivo" y "cómo reservo"; las sillas
  de bebé perdían contra la de niños).
- `V24__payment_name_and_copy_fixes.sql` — titular de pago "Roberto Ruiz" (antes "Roberto"), se quita
  "también puedes pagar por transferencia", se quita "solo uno por día" de los textos de VIP y la FAQ de
  celebración deja de re-preguntar fecha/hora/personas.
- `V25__events_faq_keyword_fix.sql` — quita la keyword suelta "privado" de "¿Hacen eventos privados?"
  (matcheaba "reserva vip privado" y anteponía la FAQ de eventos a la pregunta de cuántas personas).
- `V26`–`V31` — FAQs: parqueadero gratis y no se permite licor externo (V26), ajustes de matching (V27/V28),
  "cómo funciona la reserva" (V29), número de Llave (V30), no hay servicio de acompañantes (V31).
- `V32__closing_hours_availability.sql` — hora de cierre / "hasta agotar existencias" en disponibilidad y
  textos; reservas normales solo **sábados y lunes festivos** (VIP también domingos).
- `V33__reservation_person_type.sql` — primera pregunta de toda reserva: **persona natural o Policía Nacional**.
- `V34__advisor_phone.sql` — teléfono del asesor para las transferencias a humano.
- `V35__push_subscriptions.sql` — suscripciones Web Push del dashboard.
- `V36__owner_whatsapp_mode.sql` — modo dueño: `conversations.handoff_number` + secuencia,
  `business_config.owner_active_conversation_id`, `reservations.reminder_sent_at`,
  `reservation_drafts.off_hours_attempts` (solo agrega columnas).
- `V37__reviews.sql` — reseñas: `reservations.review_requested_at/review_rating/review_comment/attended`,
  `business_config.google_review_url` (solo agrega columnas).
- `V38__faq_tinto_y_bebidas.sql` — FAQs "¿Tienen tinto?" (cortesía) y "¿Qué bebidas tienen?", condicionales.
- `V39__daviplata.sql` — Daviplata (mismo número de Nequi/Llave) en FAQs e instrucciones de pago + FAQ "¿Aceptan Daviplata?".
- `V40__faqs_del_menu.sql` — 12 FAQs con platos y precios del menú PDF (chicharrón, recomendaciones, picadas, barril,
  costilla, pollo, res, entradas, sopa, frijolada, enchicharronados, patacones) + menú infantil con precio 
  Si cambian los precios del menú, se editan en el panel. Una pregunta concreta que nombra el menú ("¿menú infantil?",
  "¿qué tienen de tomar?") la contesta su FAQ (`specificMenuFaq`); el PDF sale solo cuando piden la carta en general.
- `V41__faqs_horario_bebidas_redes.sql` — comida hasta ~5:00 PM, bebidas (jugos naturales, limonada, gaseosas, agua, cerveza, coctelería, trago), sin pescados
  ni mariscos, fin de año, Instagram/TikTok @benditochicharron1.
- `V42__faqs_lugar_cuenta_tiempos.sql` — platos en ~10 min, no cobran servicio, cuenta dividida, sin cover, zona
  cubierta, se puede fumar, fila (llegar temprano o reservar) (última migración). Cómo llegar en bus va en el mensaje
  de ubicación; "precios" / "¿cuánto vale la comida?" mandan el PDF del menú (`isPriceListRequest`).
  También: identidad (no somos el tobogán de colores), sin atención de noche (`OpeningHours.NIGHT_ANSWER`),
  zona de juegos/fotos, promociones (→ redes), sin bonos de regalo. `ownerOnlyQuestion` manda al dueño SOLO el
  precio de bebidas (PRECIO_BEBIDAS) y para cuántos alcanza la picada (PORCION_PICADA).
- WhatsApp service: SIGTERM llama `shutdown()` (cierra el socket SIN logout: no pide QR tras un deploy).
  NUNCA usar `disconnect()` al apagar. Los mensajes entrantes se reintentan ~4 min si el backend no responde.
  Baileys fijado en 6.7.24 (tag legacy). nginx usa `resolver 127.0.0.11` + variables (sin 502 tras reinicios).
- `OpeningHours` (código): "¿están abiertos hoy?" / "¿abren mañana?" con fecha y hora reales (sáb, dom y lunes festivos,
  11:30 AM, comida hasta ~5 PM). Empleo/hojas de vida → dueño (`EMPLEO`, `MessageProcessingService.isJobInquiry`).
- **Ojo con las keywords de una palabra de 5+ letras**: el matcher también acepta palabras que empiezan con sus primeras
  5 letras ("barril" ↔ "barrio", "nochebuena" ↔ "noches", "instagram" ↔ "instalaciones"). Para esas, usar frases
  ("al barril", "el instagram"); la búsqueda por palabras distintivas cubre la palabra sola.

### Key Tables
- `conversations` → `pending_action` (VARCHAR 50) y `pending_action_data` (TEXT/JSON). Hoy solo se usa para `HUMAN_TRANSFER_OFFERED`
- `reservations` → `customer_name`, `phone_number`, `reservation_date`, `amount`, `status` (ciclo de vida del motor), `notes`, `conversation_id`, `type` (NORMAL/VIP), `slot_time`, precios, `hold_expires_at`, `idempotency_key`, `reservation_number`
- `reservation_drafts` → estado conversacional (UNIQUE `conversation_id`, `mode` CREATE/MODIFY/CANCEL, `awaiting`)
- `reservation_receipts` → comprobantes de pago subidos por WhatsApp o dashboard
- `reservation_audit_log` → auditoría de toda escritura
- `restaurant_settings` → singleton de precios/horarios/capacidad; `open_on_holiday_mondays` controla los lunes festivos
- `slot_capacity_rules`, `reservation_blocks` → reglas de cupo por día/hora y bloqueos
- `faq_items` → 73 items configured via admin API en producción. En local se cargan 73 FAQs oficiales de
  respaldo con `python3 scripts/seed_faqs_full.py --update` (idempotente; no borra filas). Quedan 6 filas
  legacy de la semilla con pregunta distinta (mismo tema); son de prioridad baja y no ganan el matching.
- `keyword_rules` → empty by default, created via admin API

### FAQs: backup local vs. 73 de producción
- `backend/scripts/faq_backup.sql` **NO es el backup de las 73**: tiene 19 filas viejas (2026-07-29) e
  incluye datos incorrectos (“viernes a domingo 11PM”, “cuando juega colombia”, “50% de descuento”).
  No restaurarlo en la demo.
- `backend/scripts/seed-faqs.js` y `seed-restaurant.sql` son semillas parciales (16/19), no las 73.
- Las 73 exactas de producción no están versionadas. Para recuperarlas, con el VPS accesible (a hoy
  — nota vieja: la IP `147.93.58.156` era del servidor anterior; el actual es `187.4.214.2`):
  ```bash
  cd /opt/MPV-Jarvis
  # SOLO Postgres; NUNCA `down -v`
  docker compose -f docker-compose.prod.yml up -d postgres
  docker exec -i wamvp_postgres pg_dump -U wamvp_user -d whatsapp_mvp \
    -t faq_items --data-only --column-inserts > /tmp/faq_items.sql
  wc -l /tmp/faq_items.sql
  ```
  Luego traer el archivo y, en local, respaldar la tabla actual y reemplazarla:
  ```bash
  docker compose exec -T postgres pg_dump -U wamvp_user -d whatsapp_mvp -t faq_items \
    --data-only --column-inserts > /tmp/faq_local_actual.sql
  docker compose exec -T postgres psql -U wamvp_user -d whatsapp_mvp -c "TRUNCATE faq_items;"
  docker compose exec -T postgres psql -U wamvp_user -d whatsapp_mvp < /tmp/faq_items.sql
  ```
  `TRUNCATE` solo en local; en producción está prohibido. Si no hay SSH, el mismo dump se puede ejecutar
  desde la terminal web de Hostinger y pegar el SQL.

---

## Key Files

### Node.js WhatsApp Service
- `whatsapp-service/src/whatsapp/client.js` — Baileys session manager, `sendTextMessage()` (line 244), `resetSession()` (line 210)
- `whatsapp-service/src/whatsapp/webhook.service.js` — Forwards messages to backend, includes `remoteJid` (line 64-73)
- `whatsapp-service/src/routes/session.routes.js` — `POST /session/reset` endpoint (line 62)

### Spring Boot Backend
- `backend/src/main/java/com/whatsappmvp/application/service/MessageProcessingService.java` — Core pipeline
- `backend/src/main/java/com/whatsappmvp/application/reservation/ReservationConversationService.java` — Conversational state machine (drafts, `handleText`/`handleReceipt`) — replaces deleted `ReservationFlowService`
- `backend/src/main/java/com/whatsappmvp/application/reservation/ReservationIntentExtractor.java` — Rules + LLM intent/data extraction
- `backend/src/main/java/com/whatsappmvp/application/reservation/ReservationAvailabilityService.java` — Slot capacity / availability
- `backend/src/main/java/com/whatsappmvp/application/reservation/RestaurantSettingsService.java` — Settings, capacity rules, blocks
- `backend/src/main/java/com/whatsappmvp/application/reservation/ReservationCalendarService.java` — Calendario: días operativos, lunes festivos, franjas y bloqueos
- `backend/src/main/java/com/whatsappmvp/application/reservation/ColombianHolidays.java` — Festivos colombianos calculados (fijos, Ley Emiliani y Semana Santa)
- `backend/src/main/java/com/whatsappmvp/application/reservation/ReservationMessages.java` — All customer-facing texts
- `backend/src/main/java/com/whatsappmvp/application/service/ReservationService.java` — Single write path: create/modify/cancel/confirm/receipts/expire, advisory locks, audit
- `backend/src/main/java/com/whatsappmvp/application/service/BusinessHoursService.java` — `isWithinBusinessHours()` checks DB `business_hours` by day-of-week
- `backend/src/main/java/com/whatsappmvp/application/service/FaqMatchingService.java` — Keyword/phrase matching
- `backend/src/main/java/com/whatsappmvp/application/service/KeywordMatchingService.java` — Matches against `keyword_rules` table
- `backend/src/main/java/com/whatsappmvp/application/service/AIService.java` — Reads system-prompt.txt from classpath + `extractReservationData()` for LLM-based extraction
- `backend/src/main/java/com/whatsappmvp/adapter/in/web/WebhookController.java` — Receives messages from Node.js, passes `remoteJid`
- `backend/src/main/java/com/whatsappmvp/adapter/in/web/WhatsappSessionController.java` — `POST /api/whatsapp/reset`
- `backend/src/main/java/com/whatsappmvp/adapter/in/web/ReservationController.java` — CRUD REST API `/api/reservations`
- `backend/src/main/java/com/whatsappmvp/adapter/in/web/ReservationConfigController.java` — `/api/reservations/configuration` (settings, capacity rules, blocks)
- `backend/src/main/java/com/whatsappmvp/adapter/dto/request/WebhookMessageRequest.java` — DTO with `remoteJid`
- `backend/src/main/java/com/whatsappmvp/adapter/dto/request/ReservationRequest.java` — DTO for creating reservations
- `backend/src/main/java/com/whatsappmvp/infrastructure/client/WhatsAppServiceClient.java` — `.block()` instead of `.subscribe()`
- `backend/src/main/java/com/whatsappmvp/infrastructure/persistence/entity/ConversationEntity.java` — Has `pendingAction`, `pendingActionData`
- `backend/src/main/java/com/whatsappmvp/infrastructure/persistence/entity/ReservationEntity.java` — Reservation model
- `backend/src/main/resources/system-prompt.txt` — System prompt for "La Montaña del Bendito Chicharrón"
- `backend/src/main/java/com/whatsappmvp/application/owner/` — modo dueño por WhatsApp (`OwnerRelayService`,
  `OwnerDigestService`, `OwnerScheduledJobs`, `OwnerText`)
- `backend/src/main/resources/db/migration/V42__faqs_lugar_cuenta_tiempos.sql` — Latest migration
- `scripts/seed_faqs_full.py` — carga/actualiza las 73 FAQs oficiales de respaldo en local (idempotente)

### Angular Frontend

**Rediseño 2026-12-15 (marca Bendito Chicharrón, pensado para el celular del dueño):**
- Paleta en `src/styles/styles.scss`: terracota `--color-primary #D9542B`, mostaza `--color-accent`, verde
  `--color-forest`, café `--color-brown`, fondo crema; títulos con `--font-display` (Fraunces) y texto Inter.
- `shared/icon.component.ts` (`<app-icon name="calendar">`): íconos SVG de trazo (Lucide, ISC) en vez de emojis.
- Inicio = **"Hoy"** (`features/today/today.component.ts`, ruta `/dashboard`): saludo, resumen (reservas hoy,
  personas, mañana, promedio de reseñas), "Necesita tu atención" (chats en `HUMAN_TAKEOVER` con su Chat #N y
  comprobantes por revisar con Ver / Aprobar / Rechazar), reservas de hoy agrupadas por hora (VIP, celebración,
  estado, botón de WhatsApp solo para celulares colombianos reales, confirmar si está sin pagar) y últimas reseñas.
  Se refresca solo con eventos del WebSocket (debounce 2,5 s). Alerta roja si WhatsApp no está conectado.
  Backend: `GET /api/today` (`TodayController`, todo en una petición).
- Las métricas técnicas viejas pasaron a `/metricas` ("Métricas del bot", enlace al final de "Hoy" y en "Más").
- Budget `anyComponentStyle` subido a 10/16 kb e `initial` a 700 kb (warning).
- Para ver el panel sin backend: build de producción y Playwright con `page.route('**/api/**')` devolviendo JSON
  de ejemplo y un JWT falso con `exp` futuro en `localStorage.wa_access_token`. Ojo: con `inlineCritical` la hoja
  global carga con `media=print` + `onload`; en capturas headless forzar `link.media='all'`.
- **Rediseño premium (2026-12-15, 2ª pasada)**: kit global `ui-*` en `styles.scss` (`ui-btn`, `ui-pill`, `ui-seg`,
  `ui-chip`, `ui-search`, `ui-field`, `ui-sheet` = ventana que sube desde abajo, `ui-toast`, `ui-empty`). Ninguna pantalla
  usa `window.confirm/prompt`: todo se confirma en una `ui-sheet` con motivos ya escritos. Pantallas reescritas en
  lenguaje sencillo: Chats (lista estilo WhatsApp con "Te están esperando" arriba; vista previa del último mensaje vía
  campos `@Transient` `lastMessagePreview/Direction/By` que llena `ConversationController.fillPreviews`), conversación
  (`GET /api/conversations/{id}` nuevo; "El bot está respondiendo / Estás atendiendo tú"; escribir pausa el bot),
  Reservas (filtros rápidos, agrupadas por día, Cupos, Precios y horarios), Respuestas del bot (FAQs como tarjetas con
  interruptor), Datos del restaurante (solo campos que usa el backend: dueño, saludo, reseñas, nombre, avanzadas;
  se quitaron horario laboral y mensaje fuera de horario porque el bot atiende 24/7), Conexión de WhatsApp y Cómo va el bot.
  En el celular el `h1` de cada página se oculta (el título ya está en la barra de arriba).
- **Marca con el logo (2026-12-15)**: logo original en `frontend/src/Logo/Logo Bendito.jpg`. Derivados en `public/brand/`
  (`logo.png` 1000 px y `logo-small.png` 480 px con fondo transparente, `wing.png` = ala del logo usada en el saludo de "Hoy"),
  íconos en `public/icons/` (apple-touch-icon 180, 192, 512, `maskable-512`, favicon) y pantallas de carga de iPhone en
  `public/splash/` (una por tamaño, enlazadas en `index.html` con `apple-touch-startup-image`). Paleta tomada del logo:
  azul `#1E88E5` (acción), naranja, rojo, verde `#2BAE4A`, rosado y negro; `--rainbow` = franja de colores de "CHICHARRÓN".
  Letras incluidas en el build con `@fontsource/fredoka` (títulos) y `@fontsource/inter` (texto): ya no se usa Google Fonts.
  `shared/install-app.component.ts` explica cómo agregarla al inicio (iPhone: Compartir → Agregar a inicio; Android: botón
  "Instalar" con `beforeinstallprompt`, que se guarda en `window.__installPrompt` desde `index.html`). Sale en "Hoy" (se
  puede cerrar) y siempre en Ajustes. `manifest.webmanifest`: `start_url /dashboard`, fondo y tema blancos, accesos a Chats y Reservas.
- `frontend/src/app/features/whatsapp/whatsapp-status.component.ts` — QR display + "Reiniciar sesión" button
- `frontend/src/app/features/reservations/reservations.component.ts` — Dashboard de reservas (buscar, crear, confirmar, cancelar, recibos, disponibilidad del día, configuración)
- `frontend/src/app/core/services/api.service.ts` — `resetWhatsapp()` + todo el API de reservas (`search/create/update/confirm/cancel/rejectReceipt/uploadReceipt/stats/day-availability/configuration`)
- `frontend/src/app/core/models/models.ts` — `Reservation`, `ReservationStatus`, `ReservationType`, receipts, settings, capacity rules, blocks, `SlotAvailability`
- `frontend/nginx.conf` — proxy `/api`, `/ws`, `/uploads` → `backend:8080` (el build de producción usa `apiUrl: '/api'`)
- `frontend/angular.json` — Budget: `anyComponentStyle` warning 6kb / error 8kb

### Tests (backend only)

**Total: 112 tests, all green in CI (0 skipped).** CI = `.github/workflows/ci.yml`, runs on every push and PR:
backend `mvn -B -ntp test` (Java 17), dashboard `ng build --configuration production`, and the WhatsApp
service (`npm ci`, `node --check`, `npm audit --audit-level=high`). Check it in GitHub → *Actions*.

- `application/reservation/` — unit tests puros (JUnit 5, sin Spring): `DateExpressionResolverTest`,
  `TimeExpressionResolverTest`, `ReservationIntentExtractorTest`, `ReservationPricingAndStatusTest`,
  `ColombianHolidaysTest`, `ReservationCalendarServiceTest`
- `application/service/FaqMatchingServiceTest` (7, Mockito) — scoring de FAQs
- `application/service/MessageProcessingServiceTest` (9, Mockito, sin BD) — pipeline: duplicados, evento
  vacío, contacto bloqueado, `HUMAN_TAKEOVER` (guarda y calla), spam (un aviso), palabra de asesor con
  borrador abierto, ubicación (texto y luego pin), envío fallido → `FAILED`, saludo + WebSocket + push
- `application/service/PerContactTaskQueueTest` (3) — orden por contacto, paralelo entre contactos, errores aislados
- `infrastructure/security/WebSocketAuthInterceptorTest` (4), `LoginAttemptServiceTest` (3),
  `config/ProductionSecretsCheckTest` (3)
- `integration/` — `PostgresTestBase` (Testcontainers `postgres:15-alpine`, todas las migraciones),
  `ReservationServiceIntegrationTest` (23) y `ReservationConversationIntegrationTest` (5, `@SpringBootTest`) = 28.
  **Testcontainers está fijado en 1.21.4** (`testcontainers.version` en el pom): Docker 29 exige la API ≥1.40
  y la versión que traía Spring Boot 3.2.1 pedía la 1.32, así que estas 28 se saltaban en silencio
  ("client version 1.32 is too old"). Si vuelven a salir *skipped*, revisar eso primero.
  Las pruebas de conversación responden las preguntas de apertura (persona natural → reserva normal) y la
  encuesta ("Solo guardar el espacio"); si se agrega otra pregunta al flujo hay que actualizarlas.
- Ejecutar local: `mvn test` en `backend/` (las de integración requieren Docker).
- Baterías locales (backend + BD Docker):
  - `python3 scripts/test_reservation_full.py` → **181/181**
  - `python3 scripts/test_dashboard_config.py` → **46/46**
  - `python3 scripts/test_ai_cases.py` → **17/17** (requiere `GROQ_API_KEY` en `.env`)
- Frontend sin setup de tests (no hay target `ng test` ni specs). Sin tests de controllers REST.

---

## Reservation Engine — Hardening E2E (última sesión)

Batería de ~90 mensajes de clientes reales enviados al webhook (`POST /api/webhook/message`, header
`X-Webhook-Secret: devsecret`) contra un backend local con la BD de Docker (`wamvp_postgres`), leyendo las
respuestas con `psql`. Reportes: `/tmp/opencode/matrix_report.txt`, `/tmp/opencode/matrix_extra*.log`
(los scripts viven en `/tmp/opencode/*.py` y **se borran al limpiar /tmp** — se recrean en ~10 min si hace falta).

### Bugs encontrados y corregidos (todos verificados E2E)

| Sintoma del cliente | Causa raiz | Fix |
|---|---|---|
| Primer mensaje "¿hacen domicilios?" → solo el saludo | PASO 6 (bienvenida) estaba ANTES de keywords/FAQ y hacía `return` | 7A/7B ahora van antes; si es pregunta sin match → pasa a IA (nunca saludo) — `looksLikeQuestion()` |
| "reserva para 10 y voy con mi perro" solo preguntaba el día | El motor de reservas se tragaba la pregunta lateral | side-FAQ en el `REPLY`: `FaqMatchingService.findMatch(msg, exclude, 3)` + `isReservationFaq()` |
| "no puedo asistir, quiero cancelar" → FAQ de política secuestraba el flujo | `intentFrom` exigía `cancelWord && mentionsReservation` | `cancelWord && (mentionsReservation \|\| (!hasDraft && !questionMark))` |
| "quiero cambiar a 6 personas" → FAQ de política | ídem con `modifyWord` | `modifyWord && (mentionsReservation \|\| !hasDraft)`; `Context` ahora lleva `hasDraft` |
| "¿me devuelven el dinero si cancelo?" entraba al flujo de cancelar | cancel demasiado agresivo sin `questionMark` | regla de arriba (`!questionMark`) |
| "ya pagué, ¿me confirmas?" sin reserva → FAQ decía "Tu reserva ha quedado confirmada" (mentira) | `PAYMENT_RECEIPT` devolvía `notHandled` y caía en FAQ | `start()` PAYMENT_RECEIPT → `askReceiptImage` / `noPendingPayment` / `noReservations` |
| "reserva para 0" / "para 50" esperaban hasta pedir la fecha | no había validacion temprana | `advanceCreate`: `partySize < 1` → `msg.partyInvalid()`; `> maxPartySize` → `handToHuman(msg.partyTooLarge)` |
| "tengo reserva a las 12" → creaba una reserva nueva | frase no estaba en `GET_RESERVATION` | agregadas "tengo reserva(s)", "ya reserve", "ya hice la reserva", "ya aparte" |
| "¿hacen domicilios?" no matcheaba keyword "domicilio" | singular/plural solo sumaba +1 | plural/singular con límite de palabra (+3) + raíz de 5 letras (+2) |
| "reserva para 4 mediodía" → recibía la FAQ de horarios pegada | el singular derivado "dia" (3 letras) entraba por `contains()` dentro de "mediodia" | formas derivadas SIEMPRE con `matchesWholeWord()` (sin atajo ≤3); side-FAQ exige score ≥3 |
| Tabla `reservation_drafts` crecía sin limite (76 filas en 1h de pruebas) | nadie borraba borradores de chats abandonados | `ReservationExpirationJob.purgeExpiredDrafts()` (cada 60s, TTL 30 min) |
| "reserva normal" → "más de 11" respondía "el espacio VIP…" (alucinaba VIP) | "Más de 11" es respuesta de personas que el extractor no parsea como número → `x.isEmpty()` devolvía el recordatorio y caía a la IA, que inventaba VIP | `isPartyPollAnswer()`: "más de N" y "N a M personas" van al motor (pide el número exacto), no al recordatorio/IA |

### Flujos verificados end-to-end
Crear (1 mensaje y por pasos), confirmar → `#`, modificar + confirmar cambio (precio recalculado),
cancelar con frase sin "reserva" y con confirmación sí/no, "no" en la confirmación, cancelar a mitad de creación,
disponibilidad por día/personas, VIP (un solo espacio por día; si está ocupado → asesor), día cerrado/fecha pasada, grupos >40 → asesor,
personas 0/negativas, pregunta de perro en medio del flujo (`QUESTION_WITH_REMINDER`), consultas de reserva
(`GET_RESERVATION`), comprobante "ya pagué" con y sin reserva pendiente, FAQ (wifi, domicilios, factura,
medios de pago, música, parqueadero, mascota, política de cancelación, horarios).

### Criterio de "excelente" para la demo
- La última pasada E2E (2026-10-19) quedó en verde: "reserva para 4 mediodía", side-FAQ "perro"/"wifi",
  VIP, modificación y cancelación. Ver "Pending / Future Work".
- IA local **sin `GROQ_API_KEY`** → contesta "En este momento no puedo procesar tu consulta…" (processed_by=AI).
  En el VPS sí hay key. Si la demo es local, exportar la key antes de arrancar.
- La BD local tiene **73 FAQs oficiales de respaldo** (cargadas con `scripts/seed_faqs_full.py`), no
  necesariamente las mismas 73 de producción. Casos como "¿cuánto cuesta el espacio VIP?" no dependen de
  FAQ: el motor responde `vipInfo()` directamente (y la FAQ de VIP se excluye del side-FAQ).
- Bug corregido: una keyword multi-palabra como `parqueadero para motos` matcheaba por el prefijo de la
  primera palabra (`parqu...`) y le robaba la FAQ general de parqueadero. Ahora el atajo de prefijo solo
  aplica a keywords de una palabra. Esto también evitó que la FAQ de “cancelar reserva” le ganara a la de
  “política de cancelación” por compartir el prefijo `cance`.
- Bug conocido (bajo): "¿me dan un descuento por mi cumpleaños?" empatan promo vs decoración y gana decoración
  (tie-break por prioridad). Arreglar si se ve en la demo.

### Cómo levantar el backend local (WSL, sin Docker CLI)
```bash
# 1) proxy TCP a Docker Desktop (una vez por sesión; sin esto Testcontainers/psql no conectan)
docker.exe run --rm -d --name tc-proxy -p 2375:2375 \
  -v /var/run/docker.sock:/var/run/docker.sock alpine/socat \
  TCP-LISTEN:2375,fork,reuseaddr,bind=0.0.0.0 UNIX-CONNECT:/var/run/docker.sock

# 2) backend local (¡ usar setsid: si no, la tool mata el proceso al hacer timeout !)
cd backend && setsid bash -c '
  JAVA_HOME=/mnt/c/Users/kevin/.jdks/temurin-17 \
  SPRING_DATASOURCE_URL=jdbc:postgresql://172.25.96.1:5432/whatsapp_mvp \
  UPLOADS_PATH=/tmp/opencode/uploads \
  exec /mnt/c/Herramientas/apache-maven-3.9.6/bin/mvn -B spring-boot:run > /tmp/opencode/backend.log 2>&1
' < /dev/null > /dev/null 2>&1 &

# 3) salud: curl localhost:8080/actuator/health  (arranca en ~40-60s)
# psql: docker.exe exec -i wamvp_postgres psql -U wamvp_user -d whatsapp_mvp -c "..."
```
**Trampas**: `pkill -f "spring-boot:run"` mata la shell propia (el patrón está en la línea de comando — usar
`ps -eo pid,args | grep -E "[s]pring..."`); integración de Docker WSL está desactivada → `docker` no existe
(solo `docker.exe`); login de prueba `admin@example.com / admin123`.

### Cómo levantar el entorno local (macOS + Docker Desktop)

```bash
# Levanta PostgreSQL + backend + dashboard Angular + simulador de WhatsApp (sin QR)
bash scripts/dev-up.sh

# URLs
#   Dashboard:  http://localhost:4200   (admin@example.com / admin123)
#   Simulador:  http://localhost:3001
#   Backend:    http://localhost:8080

# Detener sin borrar datos
bash scripts/dev-stop.sh
```

- `docker-compose.local.yml` + `backend/Dockerfile.local` existen porque las imágenes `alpine` no tienen
  manifest ARM64; el override compila el backend con `eclipse-temurin:17-jdk`.
- El nginx del frontend (`frontend/nginx.conf`) hace proxy de `/api`, `/ws` y `/uploads` a `backend:8080`,
  así el build de producción (`apiUrl: '/api'`) funciona también al abrir el dashboard en `:4200`.
- `OUTBOUND_DELAY_MIN_MS=0` / `OUTBOUND_DELAY_MAX_MS=200` en `.env` aceleran las pruebas; en producción
  el default es 5000-10000 ms.
- Para WhatsApp real con QR: `bash scripts/dev-real-wa.sh` (⚠️ usa un número BOT distinto al de producción;
  si no, el login local desconecta el de la VPS con error 440).

---

## Issues Resolved (This Session)

| Issue | Root Cause | Fix |
|---|---|---|
| QR not working | Stale session | Added resetSession endpoint |
| FAQs blocked by business hours | Business hours check was before FAQ/keyword matching | Restructured pipeline: FAQs first |
| Bot responses not reaching device | `sendText()` used `.subscribe()` (fire-and-forget) | Changed to `.block()` for error propagation |
| @lid JID not handled | Sending to `@s.whatsapp.net` instead of `@lid` | Use `remoteJid` directly for send-back |
| Angular build error | `anyComponentStyle` budget too low | Increased to `8kb` |
| Reservation created without user input | Hardcoded at "reservar" keyword, dead code (FAQ caught it first) | Replaced by the new reservation engine (`application/reservation/`) — superseded the `ReservationFlowService` SI/NO flow |
| Bot stuck asking SI/NO for reservations | 3 separate states (ASK_CONFIRMATION, CONFIRM_PARSED, COLLECT_MISSING) only accepted SI/NO | Superseded: engine parses data from any message via `ReservationIntentExtractor` |
| WhatsApp 440 conflict loop | Reconnected every 30s on conflict, triggered WhatsApp anti-spam | Max 5 retries with backoff (30s→120s), then 10min cooldown |
| WhatsApp 515 server drop | Not handled, retried immediately | 5min cooldown on515 |
| WhatsApp 401 auto-retry loop | Retried every 60s with invalid credentials, kept number blocked | No auto-retry on 401 — requires manual reset |
| AI model not found | `llama-3.3-70b-versatile` no longer available on Groq | Changed to `openai/gpt-oss-20b` via env var |
| Rate limit config ignored | `RateLimitService` hardcoded defaults, never read `application.yml` | Inject `AppProperties` instead of `BusinessConfigJpaRepository` |

---

## Modo dueño por WhatsApp (2026-12-15)

El dueño no usa el panel web: atiende todo desde su WhatsApp personal. Se reconoce por el
**"WhatsApp del dueño / asesor"** del panel (`business_config.admin_phone`; si está vacío, `ADMIN_PHONE`
del `.env`). Se comparan los últimos 10 dígitos; si WhatsApp oculta el número (`@lid`), el servicio de
WhatsApp manda el número real en `senderPhone` (de `key.senderPn` / `remoteJidAlt`).

- `WebhookController`: si el remitente es el dueño → `OwnerRelayService.handleOwnerMessage` (nunca pasa por el
  pipeline de clientes ni se guarda como contacto).
- **Transferencia** (`HumanTransferService.transferToHuman` → `OwnerRelayService.notifyTransfer`): el chat recibe
  un número corto y estable (`conversations.handoff_number`, secuencia `conversation_handoff_seq`) y al dueño le
  llega "🙋 Cliente necesita atención — Chat #12" con motivo legible (`HumanTransferService.reasonLabel`) y los
  últimos 5 mensajes. También sale un push al panel (`PushNotificationService.notifyHandoff`). El WhatsApp se
  envía **después del commit** (`TransactionSynchronization`).
- **Chat activo** (`business_config.owner_active_conversation_id`): lo que el dueño escribe sin número va ahí.
  Un aviso nuevo solo cambia el chat activo si el dueño no está atendiendo otro (si no, le dice "desliza este
  mensaje y responde"). Responder citando un aviso (`quotedText` con "Chat #N") o escribir `#N texto` elige el chat.
- El mensaje del dueño se guarda en el chat del cliente como `OUTBOUND` / `ProcessedBy.HUMAN`, se publica por
  WebSocket y sale desde el número del restaurante. Si falla, queda `FAILED` y se le avisa al dueño.
- Lo que el cliente escribe en `HUMAN_TAKEOVER` se le reenvía al dueño ("💬 Juan (Chat #12): …").
- Comandos: `#fin [N]` (vuelve al bot), `#chats`, `#hoy`, `#mañana`, `#aprobar N`, `#rechazar N motivo`, `#ayuda`.
  `#aprobar`/`#rechazar` corren **fuera** de la transacción del relevo (una excepción de `ReservationService`
  la dejaría marcada para rollback).
- **Copias al dueño** (`ReservationNotificationEvent`): `CREATED_BY_CUSTOMER`, `MODIFIED_BY_CUSTOMER`,
  `CANCELLED_BY_CUSTOMER`; el comprobante (`RECEIPT_RECEIVED`) le llega con la foto/PDF
  (`POST /messages/send/media`, base64, porque los comprobantes no son públicos).
- **Horario fuera de lo establecido**: si piden una hora que no es franja (`Reason.INVALID_SLOT`), el bot ofrece
  los horarios y avisa que si la necesita sí o sí la repita; a la segunda (o "ninguno") transfiere con
  `HORARIO_ESPECIAL` (`reservation_drafts.off_hours_attempts`).
- Las ofertas de asesor del motor guardan el motivo en `pending_action_data` (`"reason":"GRUPO_GRANDE"`,
  `"VIP_OCUPADO"`); al aceptar, el dueño ve ese motivo en vez de "aceptó hablar con un asesor".
- **Timeout a humano** solo dentro de la misma conversación (entre `human_delay_seconds` y 2 h desde la
  última respuesta del bot): antes se transfería a todo cliente que volvía días después con una pregunta sin FAQ.

**Tareas programadas** (`OwnerScheduledJobs`):
- Recordatorio al cliente el día anterior, entre las 10:00 y las 20:00 (revisa cada 15 min; `reservations.reminder_sent_at`
  evita duplicados; se marca antes de enviar). Config: `REMINDERS_ENABLED`, `REMINDERS_FROM_HOUR`, `REMINDERS_UNTIL_HOUR`.
- Resumen de la mañana al dueño a las 7:30 (`OWNER_MORNING_SUMMARY_CRON`), solo si hay reservas o chats esperando.

Tests: `OwnerTextTest` (unit) y `OwnerWhatsAppModeIntegrationTest` (Postgres + WhatsApp simulado).

### Notas de voz, reseñas y reporte semanal (2026-12-15)

- **Notas de voz**: `whatsapp-service` descarga los audios de hasta 3 min (`MAX_AUDIO_SECONDS`) y los manda en
  `mediaBase64`. `MessageProcessingService` los transcribe con `TranscriptionClient` (Whisper en Groq,
  `POST {AI_BASE_URL}/audio/transcriptions`, modelo `AI_TRANSCRIPTION_MODEL` = `whisper-large-v3-turbo`, misma
  `GROQ_API_KEY`) **antes** del lock y los procesa como TEXT; en el panel quedan como "🎤 texto". Si no se
  pudo transcribir, el bot pide que lo escriba. `TRANSCRIPTION_ENABLED=false` lo apaga.
- **Reseñas** (`ReviewService`, V37): de 11:00 a 19:00 (cada 15 min) se le envía una encuesta a cada reserva
  CONFIRMED de **ayer** que tenga chat y no esté en `HUMAN_TAKEOVER` ni esperando otra respuesta
  (`pending_action = REVIEW_REQUESTED`, `{"reservationId": ...}`). 4-5 ⭐ → enlace de Google
  (`business_config.google_review_url`, campo en el panel, debe ser https). 1-3 ⭐ → pregunta qué pasó
  (`REVIEW_COMMENT`) y avisa al dueño con la calificación y luego con el comentario. "No pude ir" →
  `reservations.attended = false`. Cualquier otro mensaje descarta la encuesta y sigue el pipeline (PASO 5.4).
  La encuesta caduca a los 3 días. `REVIEWS_ENABLED=false` lo apaga.
- **Reporte semanal** (`OwnerDigestService.weeklyReport`): lunes 8:05 (`OWNER_WEEKLY_REPORT_CRON`) y con
  `#semana`: reservas, personas, VIP, celebraciones, pagado, canceladas, vencidas, no llegaron, calificaciones
  y hasta 6 preguntas de clientes que terminaron respondidas por la IA (`MessageJpaRepository.findQuestionsAnsweredByAi`)
  para agregarlas como FAQ.

### Orden de respuesta: FAQ → IA → dueño (2026-12-15)

1. **Respuestas del bot (FAQs)**: keywords como siempre; si no hay match, `FaqMatchingService.matchByDistinctiveWords`
   busca las palabras del mensaje (4+ letras, sin `STOPWORDS`) en la pregunta y la respuesta de cada FAQ: todas
   deben estar en la misma FAQ y al menos una solo en esa ("¿tienen tinto?" → la FAQ cuya respuesta dice tinto).
2. **IA**: el prompt (`system-prompt.txt`) ya no ofrece "¿quieres un asesor?": si la pregunta es del restaurante
   y no está en la información, la IA responde solo `[PASAR_AL_ENCARGADO]`.
3. **Dueño**: `OpenAIResult.needsOwner()` (marcador, IA sin clave o caída) → `transferToHuman(..., "SIN_RESPUESTA")`
   → le llega al WhatsApp del dueño con contexto. Igual con IA apagada y con fotos/archivos que no son comprobante
   (`ARCHIVO`). Durante una reserva también, con "Cuando te responda, seguimos con tu reserva".
   Ya no hay textos que prometan "un asesor te contactará" sin avisarle a nadie.
- Encuestas de día y hora con opción final *Otro día 🙋* (→ dueño, `FECHA_ESPECIAL`) y *Otro horario 🙋* (pide la hora;
  si está por fuera → dueño, `HORARIO_ESPECIAL`). El texto de la fecha dice que las reservas son *únicamente* esos días.
- Cortesías ("gracias", "ok", "jaja", emojis) → `isSmallTalk`: respuesta corta sin IA ni dueño.
- **#guardar [N]** (dueño): la última pregunta del cliente + la última respuesta del dueño en ese chat se guardan
  como FAQ (`FaqMatchingService.keywordsFrom`). El aviso de `SIN_RESPUESTA` se lo recuerda.
- Tests: `MessageProcessingServiceTest` (marcador, IA caída, cortesías), `FaqMatchingServiceTest` (palabras
  distintivas) y `OwnerWhatsAppModeIntegrationTest` (#guardar).

Tests: `ReviewServiceTest` (unit) + casos de reseña en `OwnerWhatsAppModeIntegrationTest` + notas de voz en
`MessageProcessingServiceTest`.

---

## Seguridad (2026-12-14)

- **WebSocket autenticado**: `WebSocketAuthInterceptor` (registrado en `WebSocketConfig`) exige
  `Authorization: Bearer <JWT>` en el `CONNECT` de STOMP; `SUBSCRIBE`/`SEND` sin usuario → rechazado.
  Antes `/ws` era público: cualquiera podía suscribirse a `/topic/messages` (todos los chats) y a
  `/topic/session` (el **QR de WhatsApp** = tomar el número del restaurante).
- **El QR ya no viaja por WebSocket**: `WebhookController` publica `session-status` sin `qrCode` (con
  `hasQr: true`); el dashboard pide el QR a `GET /api/whatsapp/qr`, que requiere JWT.
- **Límite de login** (`LoginAttemptService`): 5 fallos por correo o 20 por IP en 15 min → HTTP 429
  "Demasiados intentos". La IP sale de `X-Real-IP` (la pone nginx).
- **Claves obligatorias en producción** (`ProductionSecretsCheck`, perfil `prod`): el backend no arranca si
  `JWT_SECRET`, `WA_WEBHOOK_SECRET` o `ADMIN_PASSWORD` están vacíos o con un valor de ejemplo, o si
  `ADMIN_EMAIL` es de ejemplo. Si son solo cortos, deja un `ERROR` en el log. `docker-compose.prod.yml`
  además exige esas variables (`${VAR:?…}`). `scripts/deploy.sh` revisa lo mismo **antes** de tocar nada.
- `whatsapp-service`: `ws` 8.23.2 (advisory alto). No usar `npm audit fix` a ciegas: reescribe el lockfile
  y quita los campos `libc`.
- Pendiente: el repositorio es **público** y expone la IP del VPS y el número del bot (y en el historial queda
  `propuesta-alexandra-ariza.html`, ya retirado del código); conviene pasarlo a privado (solo el dueño, Santiago13dev). Angular 17
  está fuera de soporte (actualizar fuera de este ciclo).

---

## Production Deployment (VPS Hostinger)

**Guía paso a paso para quien maneje el servidor: [`docs/DESPLIEGUE.md`](docs/DESPLIEGUE.md).**

### Scripts disponibles (`scripts/`)

| Script | Descripción |
|--------|-------------|
| `backup-db.sh` | Backup de PostgreSQL + `faqs_FECHA.csv` en `/root/backups/whatsapp-mvp` (guarda 10) |
| `deploy.sh` | Despliegue seguro: revisa `.env` → backup (+ FAQs en CSV) → git pull → build → restart → espera backend sano |
| `restore-db.sh` | Restaura base de datos desde backup |

### Despliegue en VPS

```bash
# Primera vez: clonar, configurar .env, dar permisos
cp .env.example .env && nano .env
chmod +x scripts/*.sh

# Desplegar (automático con backup)
bash scripts/deploy.sh
```

### Servidor actual (2026-12-04)

- **VPS**: Hostinger `187.4.214.2` (Ubuntu 24.04, 2 vCPU, 8 GB RAM), path `/opt/MPV-Jarvis`
- **Dominio**: `benditochicharron.tech` + `www` (registro A → `187.4.214.2` en Hostinger DNS)
- **HTTPS**: Let's Encrypt (certbot 2.9, webroot `infrastructure/certbot-webroot`) con
  renovación automática (`certbot.timer`). Deploy hook: `/etc/letsencrypt/renewal-hooks/deploy/reload-nginx.sh`
  (`docker exec wamvp_nginx nginx -s reload`).
- **Nginx**: `infrastructure/nginx/conf.d/whatsapp-mvp.prod.conf` (HTTP→HTTPS 301 + ACME challenge).
  El conf de desarrollo quedó en `infrastructure/nginx/dev/` (no se monta en producción).
- **SSH**: llave `~/.ssh/fresquitox_deploy` instalada en el VPS (root).

```bash
# Actualizar el VPS tras un push (siempre con deploy.sh: hace backup y revisa el .env)
ssh -i ~/.ssh/fresquitox_deploy root@187.4.214.2
cd /opt/MPV-Jarvis && bash scripts/deploy.sh
```

### Archivos de producción

- `docker-compose.prod.yml` — Configuración separada para VPS
- `.env.example` — Template de variables de entorno

### ⚠️ Reglas críticas

1. **NUNCA** ejecutar `docker compose down -v` (borra volúmenes y datos)
2. **NUNCA** ejecutar `docker compose -f docker-compose.prod.yml down -v`
3. **SIEMPRE** ejecutar `backup-db.sh` antes de desplegar
4. Los volúmenes PostgreSQL (`wamvp_postgres_data`) persisten FAQs, reservas y configuración
5. Flyway ejecuta migraciones automáticamente al iniciar backend (NO borra datos existentes)
6. Para restaurar: `bash scripts/restore-db.sh`
7. `docker compose down` es SEGURO (mantiene volúmenes) — solo `-v` borra datos
8. Siempre usar `docker-compose.prod.yml` en VPS (no el `docker-compose.yml` de dev)
9. **Para reiniciar containers en VPS**: usar `docker compose -f docker-compose.prod.yml restart` (NUNCA `down -v`)
10. Si se necesita un rebuild completo en VPS, usar `deploy.sh` que hace backup automático antes

### ⛔ Incidente conocido: `docker compose down -v` borró la BD

Ejecutar `docker compose down -v` (con la flag `-v`) **borra el volumen `wamvp_postgres_data`** incluyendo todas las FAQs (73 items), reservas, configuración del negocio, y datos de contactos/conversaciones. Esto ya ha ocurrido en un rebuild anterior.

**Causa raíz**: La flag `-v` en `docker compose down` elimina volúmenes nombrados. Los cambios de CSS o frontend no tienen relación — el problema fue el uso de `-v` en un rebuild del backend.

**Prevención**: Siempre usar `restart` en vez de `down -v`:
```bash
# ✅ SEGURO — reinicia sin borrar datos
docker compose -f docker-compose.prod.yml restart

# ❌ PELIGROSO — borra toda la BD
docker compose -f docker-compose.prod.yml down -v
```

---

## Pending / Future Work

- [x] Verify reservation flow end-to-end (test "reservar" → "SI" → data)
- [x] 84 tests del motor de reservas (56 unit + 28 Testcontainers; desde 2026-12-14 corren en CI)
- [x] Hardening E2E del motor de reservas: ~90 mensajes de cliente, 10 bugs corregidos (ver
      "Reservation Engine — Hardening E2E")
- [x] **Lunes festivos (2026-10-19)**: calendario colombiano (`ColombianHolidays`), configuración
      `open_on_holiday_mondays` en dashboard, V11 y fix del resolver para “lunes 2 de noviembre”.
      E2E 171/171, dashboard 46/46, IA 17/17 y 56 unit en verde.
- [x] **Última pasada E2E (2026-10-19, local macOS)**: VIP info/creación, un solo VIP por día (si está
      ocupado se ofrece asesor), normal,
      modificación 5→6 (precio fijo $40.000), cancelación + liberación del día VIP, "reserva para 4 mediodía"
      y side-FAQ "perro"/"wifi" con recordatorio.
- [x] **73 FAQs oficiales de respaldo en local** (`scripts/seed_faqs_full.py --update`) y fix del matcher
      para keywords multi-palabra; baterías 171/171 (E2E), 46/46 (dashboard/config) y 17/17 (IA).
- [ ] **Recuperar las 73 exactas del VPS** cuando esté accesible (el disco puede seguir vivo; ver
      “FAQs: backup local vs. 73 de producción”). Mientras tanto, el set local cubre los temas oficiales.
- [ ] Limpiar 6 filas legacy de FAQs con pregunta distinta (mismo tema, prioridad baja) cuando se
      reemplace el set local por el dump de producción.
- [ ] `GROQ_API_KEY` en local si la demo se hace sin VPS (si no, la IA contesta el fallback genérico)
- [ ] Tie-break de FAQs con score empatado ("descuento" vs "cumpleaños")
- [x] Tests del pipeline `MessageProcessingService` (9) — 2026-12-14
- [ ] Tests for REST controllers (`ReservationController`, `ReservationConfigController`)
- [ ] Frontend test setup (karma/jasmine) + specs for `reservations.component.ts`
- [x] CI (`.github/workflows/ci.yml`): backend + dashboard + servicio de WhatsApp en cada push/PR — 2026-12-14
- [x] Seguridad: WebSocket con JWT, QR fuera del WebSocket, límite de login, claves obligatorias — 2026-12-14
- [ ] Desplegar en el VPS la versión del 2026-12-14 (`docs/DESPLIEGUE.md`) y respaldar las 73 FAQs (CSV)
- [ ] Repositorio privado (lo decide el dueño) y actualizar Angular 17 (fuera de soporte)
- [ ] Business hours configuration in DB — check `business_hours` table rows
- [ ] WhatsApp connection stability (440/408 errors on reconnect)
- [ ] Rate limit tuning
- [ ] Multi-language support
- [ ] Image/document handling beyond auto-response

---

## Restaurant Info: "La Montaña del Bendito Chicharrón"

- **Type**: Restaurante colombiano, chicharrón y comida tradicional
- **Horario**: Sábados y domingos 11:30 AM hasta agotar existencias + lunes festivos
- **Reservas normales**: solo sábados y lunes festivos (VIP: sábados, domingos y lunes festivos)
- **Reservas**: Horarios sugeridos 11:10 AM, 12:00 PM, 12:30 PM, 1:00 PM
- **Datos para reserva**: Nombre, fecha, personas, motivo, homenajeado, hora
- **Decoración**: $40.000 COP
- **Tiempo máximo de espera**: 15 min (después sujeto a disponibilidad)
- **Política cancelación**: No hay devolución, dinero queda para otra fecha
- **Pagos**: Nequi, efectivo, transferencia, Llave
- **Domicilios**: NO
- **Pet Friendly**: Sí (traer bolsa para residuos)
- **WiFi**: NO
- **Factura electrónica**: Sí
- **Capacidad**: 112 mesas
- **Música**: Ocasionalmente en vivo los domingos
- **System prompt**: `backend/src/main/resources/system-prompt.txt` (AIService reads from classpath)
- **IA**: Groq API (openai/gpt-oss-20b) — solo como fallback cuando FAQ/keywords no matchean

---

## WhatsApp Connection Troubleshooting

### El bot deja de responder pero el dashboard sigue en CONNECTED (fix 2026-12-09)

Síntoma: `/session/status` y el dashboard decían `CONNECTED`, pero ningún mensaje recibía respuesta desde
hacía días. En los logs de `wamvp_whatsapp` solo aparecía `[WA] Connection closed` (statusCode 428 / 500)
y **nunca** un `Scheduling reconnect`.

| Causa | Fix en `whatsapp-service/src/whatsapp/client.js` |
|---|---|
| Con un código no contemplado (428, 500…) se programaba `connect()`, pero `sock` seguía apuntando al socket muerto y el estado seguía `CONNECTED`; `connect()` salía por el guard "Ya hay una sesión conectada" | en `connection === 'close'` se suelta SIEMPRE el socket y se pasa a `CONNECTING` antes de programar la reconexión; `connect()` solo se omite si el socket está realmente abierto (`sock.ws.isOpen`) |
| El health check se había detenido y solo miraba `sock.ws.isOpen` (un socket zombi puede reportarse abierto) | health check cada 45 s con prueba activa (`onWhatsApp` propia con timeout 15 s); 2 fallos seguidos reconectan |
| Nada vigilaba el estado global | watchdog cada 60 s: `CONNECTED` sin socket o sin respuesta >3 min → `forceReconnect` |
| El handler hacía `await notifyAdminDisconnect()` (HTTP al backend) antes de reconectar y podía colgarse | el aviso pasó a ser solo log (el backend no usaba el flag `alert`); se notifica con `setStatus` |

Extra: en 401 (o al pulsar "Reiniciar sesión") las credenciales se **respaldan** como
`sessions/default.bak-<motivo>-<ts>` (se conservan 3 copias) antes de descartarlas, en vez de borrarse
sin rastro. Un 401 significa que el teléfono desvinculó el dispositivo o la sesión caducó: hay que
escanear el QR otra vez desde **el teléfono del restaurante** (WhatsApp → Dispositivos vinculados →
Vincular un dispositivo). El operador recibe un push de aviso (ver "Notificaciones push del dashboard").

### "Desconectar" congelaba el dashboard (fix 2026-11-12)

Síntoma: al pulsar **Desconectar** la pantalla se quedaba en "Conectando…" y el bot dejaba de recibir
mensajes aunque el estado siguiera diciendo `CONNECTED`.

| Causa | Fix |
|---|---|
| `disconnect()` hacía `sock.logout()` sobre un socket ya cerrado → Baileys lanza `Connection Closed` (428) → el servicio devolvía **500** → el dashboard nunca actualizaba | `disconnect()` ya no lanza: si `logout()` falla cierra el socket a la fuerza, limpia el estado y deja `DISCONNECTED`; la ruta responde **200** con `warning` |
| El health check hacía `if (!sock …) return;` → con estado `CONNECTED` y socket muerto no reconectaba nunca | si hay `CONNECTED` sin socket → `forceReconnect('SOCKET_MISSING')` |
| La pantalla solo actualizaba si la petición era exitosa | el botón refresca el estado incluso con error (`catchError(() => of(null))` + `refreshStatus()`) |

Para recuperar el bot sin escanear QR otra vez: `docker restart wamvp_whatsapp` (reconecta con las
credenciales del volumen `wa_sessions`).

### QR estable (fix 2026-11-05)

Síntomas previos: al escanear, la sesión se cerraba y volvía a abrir, y el QR cambiaba a mitad del escaneo.

| Causa | Fix en `whatsapp-service/src/whatsapp/client.js` |
|---|---|
| `qrTimeout` por defecto: el primer QR dura 60 s y los siguientes solo 20 s | `qrTimeout: 60_000` + `qrGeneratedAt` y `expiresInMs` en `/session/qr` |
| `connect()` podía crear un segundo socket (doble QR / 440) | flag `connecting` + cierre explícito del socket anterior + `currentSock !== sock` ignora eventos viejos |
| 515 (`restartRequired`) tras escanear: se esperaban **3 minutos** | reconecta en **3 s** con las credenciales guardadas; a los 3 seguidos, pausa de 3 min |
| 401 en bucle: cada cierre borraba credenciales y reintentaba sin límite | máximo 2 auto-resets cada 15 min; después pide "Reiniciar sesión" manual |
| Health check enviaba presence cada 45 s y forzaba reconexión | solo verifica `sock.ws.isOpen` (sin falsos positivos) |
| Dashboard mostraba el QR "parpadeando" | polling cada 5 s, contador de vencimiento y barra de progreso; el QR se mantiene hasta que llega uno nuevo |

**Si vuelve a desconectarse al escanear**, mirar `docker logs wamvp_whatsapp --tail 30`: el `statusCode` dice la causa
(440 = mismo número en otra instancia/WhatsApp Web, 401 = dispositivo desvinculado, 515 = reinicio normal).

### Error Codes Reference

| Code | Meaning | Action |
|------|---------|--------|
| **401** | Logged out — credentials invalid | Manual reset required. DO NOT auto-retry (keeps number blocked) |
| **403** | Forbidden — number may be banned | Stop. Check WhatsApp Business status |
| **440** | Conflict — another device connected | Close all WhatsApp Web sessions, unlink all devices, then reset |
| **408** | Timeout — connection unstable | Auto-retry with exponential backoff (handled by code) |
| **515** | Server dropped connection — rate limit | Wait 5 minutes, then retry. Usually temporary |
| **463** | Message undeliverable in ack | Transient — caused by unstable connection |

### Reset Session Flow (VPS)

```bash
# 1. Stop service
docker stop wamvp_whatsapp

# 2. Delete ALL session files
docker run --rm -v wamvp_wa_sessions:/sessions alpine sh -c "rm -rf /sessions/default/*"

# 3. Restart
docker start wamvp_whatsapp

# 4. Monitor QR
docker logs wamvp_whatsapp -f --tail 10

# 5. Scan QR from PHONE (not WhatsApp Web)
#    WhatsApp Business → Settings → Linked Devices → Link a Device
```

### Critical: 401 Auto-Retry Anti-Pattern

**NEVER auto-retry on 401.** Each retry with invalid credentials tells WhatsApp "same device trying again" and keeps the number blocked. The 401 handler in `client.js` sets status to DISCONNECTED and stops. User must manually trigger `POST /session/reset`.

### After Too Many Failed Attempts

If you see repeated 440/515/401 errors:
1. **Stop the service completely** (`docker stop wamvp_whatsapp`)
2. **Wait 1-2 hours** for WhatsApp rate limiting to clear
3. Delete session files
4. Restart and scan QR fresh

### Deploy After Fixes

```bash
cd /opt/MPV-Jarvis
bash scripts/deploy.sh   # backup + revisión del .env + espera a que el backend quede sano
```

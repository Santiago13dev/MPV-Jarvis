<p align="center">
  <img src="frontend/public/brand/logo.png" alt="El Bendito Chicharrón" width="260">
</p>

<h1 align="center">Bendito Chat</h1>

<p align="center">
  Bot de WhatsApp y panel de administración para <b>La Montaña del Bendito Chicharrón</b> (Sibaté, Cundinamarca).<br>
  Responde a los clientes las 24 horas, toma reservas y le pasa al dueño, directo a su WhatsApp, solo lo que de verdad necesita una persona.
</p>

<p align="center">
  <a href="https://benditochicharron.tech">benditochicharron.tech</a> ·
  <a href="docs/DESPLIEGUE.md">Guía de despliegue</a> ·
  <a href="AGENTS.md">Notas técnicas</a>
</p>

---

## Contenido

1. [Qué hace](#1-qué-hace)
2. [Cómo responde el bot](#2-cómo-responde-el-bot)
3. [El dueño atiende desde su WhatsApp](#3-el-dueño-atiende-desde-su-whatsapp)
4. [El panel](#4-el-panel)
5. [Arquitectura](#5-arquitectura)
6. [Estructura del proyecto](#6-estructura-del-proyecto)
7. [Probarlo en un computador](#7-probarlo-en-un-computador)
8. [Despliegue en el servidor](#8-despliegue-en-el-servidor)
9. [Variables de entorno](#9-variables-de-entorno)
10. [Pruebas y calidad](#10-pruebas-y-calidad)
11. [Estabilidad: qué pasa cuando algo falla](#11-estabilidad-qué-pasa-cuando-algo-falla)
12. [Solución de problemas](#12-solución-de-problemas)
13. [Reglas que no se rompen](#13-reglas-que-no-se-rompen)

---

## 1. Qué hace

**Para los clientes (por WhatsApp)**

| | |
|---|---|
| 💬 **Responde al instante** | Horario, menú y precios, ubicación y cómo llegar en bus, parqueadero, mascotas, niños, zona de juegos, medios de pago, bebidas, redes sociales y decenas de preguntas frecuentes más. |
| 📅 **Toma reservas** | Sábados, domingos y lunes festivos. Encuestas con botones para la hora, las personas y la celebración; revisa cupos en tiempo real; zona VIP. |
| 💳 **Pagos** | Indica cómo pagar (Nequi / Daviplata), recibe el comprobante y se lo pasa al dueño para que lo apruebe. |
| 🎙️ **Notas de voz** | Entiende audios de hasta 3 minutos. |
| 📋 **Menú en PDF** | Lo envía cuando lo piden ("menú", "precios"); a una pregunta concreta ("¿cuánto vale la picada 3?") responde el precio directo. |
| ⏰ **Recordatorios** | Avisa al cliente el día anterior a su reserva. |
| ⭐ **Reseñas** | Al día siguiente pregunta cómo le fue: con 4 o 5 estrellas le envía el enlace de Google; con 3 o menos le avisa al dueño. |

**Para el dueño**

- Atiende desde su propio WhatsApp: le llegan solo los clientes que necesitan una persona.
- Recibe las reservas nuevas, los comprobantes y un resumen cada mañana y cada semana.
- Tiene un panel instalable como app en iPhone, Android y computador, pensado para alguien que no es experto en tecnología.

---

## 2. Cómo responde el bot

Cada mensaje sigue este orden. Lo que se responde en un paso ya no pasa al siguiente:

```
Mensaje del cliente
   │
   ├─ 1. Preguntas que solo sabe el dueño ──────────► WhatsApp del dueño
   │     (trabajo / hoja de vida, precio de bebidas, para cuántos alcanza una picada)
   │
   ├─ 2. Reservas en curso, ubicación, menú en PDF, "¿abren hoy?" ─► respuesta automática
   │
   ├─ 3. Respuestas guardadas (FAQs) ───────────────► respuesta automática
   │
   ├─ 4. Inteligencia artificial (Groq) ────────────► respuesta con la información oficial
   │
   └─ 5. Nadie sabe la respuesta ───────────────────► WhatsApp del dueño
```

- **Las FAQs están en la base de datos.** Se crean y editan desde el panel (*Ajustes → Respuestas del bot*) o con `#guardar` desde WhatsApp. Las que vienen por defecto están en `backend/src/main/resources/db/migration/` (V21 a V42).
- **La IA no inventa.** Usa solo `backend/src/main/resources/system-prompt.txt`. Si no sabe algo, pasa el chat al dueño.
- **Identidad:** el bot siempre aclara que *no* es "el restaurante del tobogán de colores" (es otro lugar).

---

## 3. El dueño atiende desde su WhatsApp

Cuando un cliente necesita una persona, al dueño le llega un aviso con el número de chat y el motivo. Lo que escriba se le envía al cliente desde el número del restaurante.

| Comando | Qué hace |
|---|---|
| *(escribir normal)* | Se lo envía al cliente que está atendiendo. |
| *(responder a un aviso)* | Va a ese cliente. |
| `#12 hola` | Le escribe al Chat #12. |
| `#fin` | El bot vuelve a atender al cliente. |
| `#chats` | Clientes que esperan respuesta. |
| `#hoy` / `#mañana` | Reservas del día. |
| `#semana` | Resumen de la semana (reservas, reseñas, preguntas nuevas). |
| `#guardar` | El bot aprende la última respuesta para contestarla solo la próxima vez. |
| `#aprobar 104` | Confirma el pago de la reserva #104. |
| `#rechazar 104 motivo` | Pide otro comprobante. |
| `#ayuda` | Muestra esta lista. |

---

## 4. El panel

`https://benditochicharron.tech` — se instala como app (iPhone: *Compartir → Agregar a inicio*; Android/PC: *Instalar*).

| Pantalla | Para qué |
|---|---|
| **Hoy** | Reservas del día, pagos por revisar, clientes esperando y reseñas recientes. |
| **Chats** | Conversaciones; tomar o devolver un chat al bot. |
| **Reservas** | Lista, cupos por hora, precios y horarios; crear, cambiar o cancelar. |
| **Ajustes** | Conexión de WhatsApp (QR), respuestas del bot, datos del restaurante y métricas. |

Notificaciones push, logo propio, fechas en español (es-CO) y sesión de 30 días.

---

## 5. Arquitectura

```
                 ┌────────────────────┐
  Clientes ─────►│  WhatsApp (Baileys)│  whatsapp-service · Node 20
  Dueño   ◄─────►│  sesión por QR     │
                 └─────────┬──────────┘
                           │ webhook (secreto compartido)
                 ┌─────────▼──────────┐       ┌──────────────┐
                 │  Backend           │──────►│  Groq (IA y  │
                 │  Spring Boot 3.2   │       │  voz)        │
                 │  Java 17 · Flyway  │       └──────────────┘
                 └───┬───────────┬────┘
                     │           │ REST + WebSocket
              ┌──────▼─────┐ ┌───▼───────────────┐
              │ PostgreSQL │ │ Panel Angular 17  │
              │ 15         │ │ (PWA)             │
              └────────────┘ └───────────────────┘
                     Todo detrás de Nginx con HTTPS (Let's Encrypt)
```

| Capa | Tecnología |
|---|---|
| WhatsApp | Node.js 20 + Baileys 6.7.24 (fijada). Twilio como alternativa (`WA_PROVIDER=twilio`). |
| Backend | Spring Boot 3.2, Java 17, JPA, Flyway, WebSocket (STOMP), Web Push |
| Base de datos | PostgreSQL 15 |
| IA | Groq (`openai/gpt-oss-20b`) + Whisper para notas de voz |
| Panel | Angular 17, PWA con service worker solo para notificaciones |
| Infraestructura | Docker Compose, Nginx, Certbot, VPS Hostinger |

---

## 6. Estructura del proyecto

```
MPV-Jarvis/
├── backend/                     API Spring Boot
│   └── src/main/
│       ├── java/com/whatsappmvp/
│       │   ├── adapter/in/web/        Controladores REST y webhooks
│       │   ├── application/service/   Flujo de mensajes, FAQs, horario
│       │   ├── application/reservation/  Motor de reservas
│       │   ├── application/owner/     Modo dueño, reseñas, reportes
│       │   └── infrastructure/        BD, clientes HTTP (WhatsApp, Groq), seguridad
│       └── resources/
│           ├── db/migration/          Migraciones Flyway (V1–V42)
│           └── system-prompt.txt      Información oficial para la IA
├── whatsapp-service/            Conexión con WhatsApp (QR, envío, encuestas)
├── frontend/                    Panel Angular (PWA) + nginx.conf del panel
├── infrastructure/nginx/        Proxy HTTPS de producción
├── scripts/                     deploy.sh, backup-db.sh, restore-db.sh, simulador
├── docs/                        DESPLIEGUE.md y documentación de diseño
├── docker-compose.prod.yml      Producción (VPS)
├── docker-compose.pruebas.yml   Prueba local con WhatsApp simulado
├── docker-compose.yml           Desarrollo
├── .env.example                 Plantilla de variables
└── AGENTS.md                    Notas técnicas y decisiones (léelo antes de cambiar código)
```

---

## 7. Probarlo en un computador

Requisitos: Docker Desktop y Node 20.

```bash
cp .env.example .env                                  # valores de prueba
docker compose -f docker-compose.pruebas.yml up -d --build
node scripts/fake-wa-service.js                       # WhatsApp simulado en http://localhost:3001
```

- Panel: http://localhost:14200 · API: http://localhost:18080
- En el simulador se chatea como cliente o con el botón **"Ser el dueño"**.
- Apagar sin borrar datos: `docker compose -f docker-compose.pruebas.yml stop`

Sin `GROQ_API_KEY` la IA está apagada: lo que no tenga FAQ se pasa al dueño.

---

## 8. Despliegue en el servidor

Guía completa: **[docs/DESPLIEGUE.md](docs/DESPLIEGUE.md)**. Resumen (en `/opt/MPV-Jarvis`):

```bash
git pull
bash scripts/deploy.sh
```

`deploy.sh` revisa el `.env`, **saca un backup de la base**, construye, reinicia y espera a que el backend esté sano. Si el `.env` tiene un problema, no toca nada.

Backup automático cada noche (se configura una sola vez):

```bash
( crontab -l 2>/dev/null; echo "30 3 * * * cd /opt/MPV-Jarvis && bash scripts/backup-db.sh >> /var/log/bendito-backup.log 2>&1" ) | crontab -
```

Restaurar un backup: `bash scripts/restore-db.sh`.

---

## 9. Variables de entorno

Se definen en `.env` (plantilla en `.env.example`). **Nunca** se suben a GitHub.

| Variable | Para qué |
|---|---|
| `POSTGRES_DB`, `POSTGRES_USER`, `POSTGRES_PASSWORD` | Base de datos. La contraseña no se cambia solo en el `.env` (ver DESPLIEGUE.md). |
| `JWT_SECRET` | Firma de las sesiones del panel (mínimo 64 caracteres). |
| `PANEL_SESSION_MS` | Duración de la sesión del panel (por defecto 30 días). |
| `WA_WEBHOOK_SECRET` | Secreto entre el servicio de WhatsApp y el backend. |
| `WA_SESSION_NAME`, `WA_SERVICE_PORT`, `WA_PROVIDER` | Conexión de WhatsApp (`baileys` o `twilio`). |
| `ADMIN_EMAIL`, `ADMIN_PASSWORD` | Acceso al panel. |
| `ADMIN_PHONE` | WhatsApp del dueño (recibe los avisos y atiende). |
| `GROQ_API_KEY`, `AI_MODEL`, `AI_BASE_URL` | Inteligencia artificial y notas de voz. |
| `PUSH_ENABLED`, `VAPID_*` | Notificaciones push del panel (`scripts/gen-vapid-keys.sh`). |
| `TWILIO_*` | Solo si se usa Twilio en vez de Baileys. |

En producción el backend no arranca si detecta contraseñas o claves de ejemplo.

---

## 10. Pruebas y calidad

Cada cambio que llega a GitHub pasa por **GitHub Actions** (`.github/workflows/ci.yml`):

| Job | Qué revisa |
|---|---|
| Backend | `mvn test`: pruebas unitarias y de integración con PostgreSQL real (Testcontainers), incluyendo las FAQs y el flujo de reservas. |
| Dashboard | `ng build` de producción. |
| WhatsApp service | Instalación y sintaxis. |

Pruebas manuales recomendadas después de cada despliegue:
1. Desde el celular del dueño: `#ayuda`.
2. Desde otro celular: "hola", "¿abren hoy?", "quiero reservar", "quiero hablar con un asesor".
3. Abrir el panel en el celular y en el computador.

---

## 11. Estabilidad: qué pasa cuando algo falla

| Situación | Qué hace el sistema |
|---|---|
| Se reinicia el servidor o se hace un deploy | La sesión de WhatsApp queda guardada: el bot vuelve solo, **sin escanear el QR**. |
| Llega un mensaje mientras el backend reinicia | Se reintenta durante ~4 minutos; no se pierde. Los duplicados se ignoran. |
| La conexión con WhatsApp se queda "muda" | Una revisión cada 45 s la detecta y reconecta. |
| WhatsApp corta la conexión | Reconexión automática con espera progresiva. |
| El número se abre en otro lado (WhatsApp Web, otro servidor) | Reintenta con pausas y, si sigue, muestra el motivo en el panel. |
| Un contenedor se cae | Docker lo reinicia (`restart: unless-stopped`). Nginx vuelve a encontrarlo solo (sin error 502). |
| Se publica una versión nueva del panel | El celular carga siempre la última (index.html sin caché). |
| El celular pasa de wifi a datos o se bloquea | El panel se reconecta y se actualiza al volver. |
| WhatsApp se desconecta | El dueño recibe una notificación push y "Hoy" muestra un aviso rojo. |

> ⚠️ Baileys es una conexión **no oficial** con WhatsApp. Usar un número dedicado al bot y no hacer envíos masivos. Si el negocio crece, migrar a la API oficial (Twilio ya está soportado).

---

## 12. Solución de problemas

| Problema | Qué hacer |
|---|---|
| El panel pide escanear el QR | *Ajustes → Conexión de WhatsApp*, escanear desde *WhatsApp → Dispositivos vinculados* en el celular del restaurante. |
| "Ese número se está usando en otro lado" | Cerrar WhatsApp Web u otros dispositivos vinculados que sobren y tocar **Conectar**. |
| Error 401 repetido | WhatsApp cerró la sesión. Esperar 1–2 h y usar **Empezar de cero con un código nuevo**. |
| El bot responde algo desactualizado | Editarlo en *Ajustes → Respuestas del bot*, o responder desde WhatsApp y escribir `#guardar`. |
| Ver qué está pasando | `docker compose -f docker-compose.prod.yml logs -f backend whatsapp-service` |
| Reiniciar un servicio | `docker compose -f docker-compose.prod.yml restart whatsapp-service` |

---

## 13. Reglas que no se rompen

- ❌ **Nunca** `docker compose ... down -v`: borra la base de datos y la sesión de WhatsApp.
- ✅ Siempre desplegar con `scripts/deploy.sh` (hace backup antes).
- ❌ Nunca `TRUNCATE faq_items` en producción: las respuestas editadas por el dueño viven ahí.
- ❌ No probar ataques contra el sitio en vivo.
- ✅ Los cambios de FAQs por defecto van en una migración nueva (`V43__...sql`), nunca editando una ya aplicada.
- 📖 Antes de tocar código, leer [AGENTS.md](AGENTS.md).

---

<p align="center"><sub>Hecho para La Montaña del Bendito Chicharrón · Sibaté, Cundinamarca</sub></p>

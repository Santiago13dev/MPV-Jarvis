# Guía de despliegue — Bendito Chicharrón

Guía corta para quien tenga acceso al servidor (VPS de Hostinger, carpeta `/opt/MPV-Jarvis`).
Sirve para llevar a producción los cambios que ya están en la rama `master` de GitHub.

> ⛔ **Nunca** ejecutes `docker compose down -v` ni `docker compose -f docker-compose.prod.yml down -v`.
> Esa `-v` borra la base de datos completa (reservas, FAQs, configuración). Ya pasó una vez.

---

## 1. Entrar al servidor

Desde la terminal de tu computador (o la terminal web de Hostinger):

```bash
ssh root@IP_DEL_SERVIDOR
cd /opt/MPV-Jarvis
```

## 2. Revisar el `.env` (solo la primera vez después de esta actualización)

Desde esta versión el backend **se niega a arrancar** si el `.env` tiene claves de ejemplo
(por seguridad: con esas claves cualquiera podía entrar al panel). Abre el archivo:

```bash
nano .env
```

Revisa estas líneas:

| Variable | Qué debe tener |
|---|---|
| `JWT_SECRET` | Una clave larga y aleatoria (64 caracteres o más) |
| `WA_WEBHOOK_SECRET` | Otra clave aleatoria (24 caracteres o más) |
| `POSTGRES_PASSWORD` | **No la cambies** si la base ya existe: Postgres guarda la contraseña de cuando se creó |
| `ADMIN_EMAIL` | El correo con el que entran al panel (no `admin@example.com` ni `tu@email.com`) |
| `ADMIN_PASSWORD` | La contraseña del panel, 12 caracteres o más |
| `GROQ_API_KEY` | La llave de Groq (la que ya está funcionando) |
| `AI_MODEL` | `openai/gpt-oss-20b` (los modelos `llama3-…` y `llama-3.1-8b-instant` ya no existen en Groq) |

Para generar una clave aleatoria:

```bash
openssl rand -base64 48
```

Guarda con `Ctrl+O`, `Enter` y sal con `Ctrl+X`.

**Qué pasa al cambiar cada una:**

- `JWT_SECRET`: todos los que tengan el panel abierto tendrán que volver a iniciar sesión. Nada más.
- `WA_WEBHOOK_SECRET`: no pasa nada visible (se usa entre el servicio de WhatsApp y el backend,
  y los dos la leen del mismo `.env`).
- `ADMIN_PASSWORD`: al arrancar, el backend actualiza la contraseña del usuario administrador.
- `ADMIN_EMAIL`: si lo cambias, se crea un usuario administrador **nuevo**; el anterior sigue existiendo.
  Si el correo actual ya es real, déjalo igual.

## 3. Desplegar

```bash
bash scripts/deploy.sh
```

El script hace todo en orden y se detiene si algo está mal:

1. **Revisa el `.env`.** Si hay un valor de ejemplo, avisa cuál y **no toca nada**: el bot sigue
   funcionando con la versión anterior. Corrige el `.env` y vuelve a correr el script.
2. **Saca un backup** de toda la base en `/root/backups/whatsapp-mvp/backup_FECHA.sql.gz`
   y una copia de las FAQs en `faqs_FECHA.csv` (se abre en Excel). Guarda los últimos 10.
3. Descarga los cambios de GitHub y **reconstruye** (el bot sigue atendiendo mientras tanto).
4. Reinicia con la versión nueva y **espera hasta 3 minutos** a que el backend quede sano.

Si todo sale bien, termina con `✅ Despliegue completado: backend sano.`

Si dice `❌ El backend no quedó sano`, muestra las líneas del error. La causa más común es el `.env`:
corrígelo y vuelve a correr `bash scripts/deploy.sh`. Los datos no se pierden.

## 4. Probar que todo funciona (5 minutos)

1. **Panel:** entra a https://benditochicharron.tech con el correo y la contraseña del `.env`.
   En la sección de WhatsApp el estado debe decir **CONNECTED**. No hace falta escanear el QR de nuevo:
   la sesión se conserva entre despliegues.
2. **Bot:** desde un celular que no sea el del restaurante, escribe al WhatsApp del restaurante:
   - `hola` → debe llegar el saludo y luego la ubicación.
   - `¿tienen wifi?` → debe responder la pregunta frecuente.
   - `quiero reservar para 4` → debe preguntar si es persona natural o de la Policía.
     Puedes cancelar escribiendo `cancelar`.
3. **Panel en vivo:** con el panel abierto, los mensajes de esa prueba deben aparecer solos, sin recargar.

Si el bot no responde:

```bash
docker logs wamvp_backend --tail 50
docker logs wamvp_whatsapp --tail 30
```

Si el estado de WhatsApp no es CONNECTED, primero prueba `docker restart wamvp_whatsapp`
(reconecta sin pedir QR). Solo si dice que hay que escanear, escanéalo desde **el celular del restaurante**:
WhatsApp → Dispositivos vinculados → Vincular un dispositivo.

## 5. El dueño atiende desde su WhatsApp

En el panel → **Configuración** → **WhatsApp del dueño / asesor**, escribe el celular personal del dueño
(por ejemplo `573142617362`). **No** pongas el número del bot.

Desde ese celular el dueño le escribe al WhatsApp del restaurante:

- `#ayuda` → le muestra cómo funciona.
- Cuando un cliente pide una persona, le llega un aviso con **Chat #número**. Lo que el dueño escriba se le
  envía al cliente desde el WhatsApp del restaurante. Para elegir otro cliente: deslizar el aviso y responder,
  o escribir `#12 mensaje`.
- `#fin` → el bot vuelve a atender a ese cliente.
- `#hoy` / `#mañana` → reservas del día. `#chats` → clientes esperando.
- Comprobantes: llega la foto; `#aprobar 104` confirma la reserva y le avisa al cliente; `#rechazar 104 motivo`
  le pide otro comprobante.
- Además le llega copia de cada reserva nueva, cambio o cancelación, y un resumen cada mañana a las 7:30.

A los clientes les llega un recordatorio el día anterior a su reserva (entre 10 a.m. y 8 p.m.).

**Reseñas en Google:** ya viene configurado el enlace directo
`https://search.google.com/local/writereview?placeid=ChIJ80YWPwALP44Rs8Fz5aHh-aU` (se puede cambiar en el panel →
Ajustes → Datos del restaurante). Al día siguiente de cada reserva el bot le
pregunta al cliente cómo le fue; a quien da 4 o 5 estrellas le envía ese enlace, y si alguien da 3 o menos, el
dueño recibe la calificación y el comentario por WhatsApp. Sin enlace configurado, solo da las gracias.

**Notas de voz:** el bot entiende audios de hasta 3 minutos (usa la misma llave de Groq). El lunes a las 8 a.m.
el dueño recibe el resumen de la semana (también con `#semana`).

**Prueba rápida:** desde el celular del dueño escribe `#ayuda` al WhatsApp del restaurante. Desde otro celular
escribe "quiero hablar con un asesor": al dueño le debe llegar el aviso; respóndele y el mensaje le llega al cliente.

**Backup automático todas las noches (recomendado, una sola vez):**

```bash
( crontab -l 2>/dev/null; echo "30 3 * * * cd /opt/MPV-Jarvis && bash scripts/backup-db.sh >> /var/log/bendito-backup.log 2>&1" ) | crontab -
```

**Sesión del panel:** dura 30 días (`PANEL_SESSION_MS` en el `.env`). La conexión de WhatsApp ya NO se cierra al
reiniciar o actualizar: el bot vuelve solo, sin escanear el QR otra vez. Los mensajes que lleguen mientras el
backend reinicia se reintentan durante ~4 minutos, así que no se pierden.

## 6. Si algo sale muy mal: volver al backup

```bash
bash scripts/restore-db.sh
```

Muestra los backups disponibles, pide el nombre del archivo y confirma antes de reemplazar la base.
Úsalo solo si se perdieron o dañaron datos; un error de arranque se arregla corrigiendo el `.env`.

## Qué trae esta actualización

- **El dueño atiende desde su WhatsApp** (sección 5): clientes transferidos, reservas, comprobantes,
  resumen diario. Recordatorio automático al cliente el día anterior.
- **Horario especial:** si piden una hora fuera del horario, el bot ofrece los horarios; si insisten, pasa al dueño.

- **Seguridad:** el canal en vivo del panel exige iniciar sesión (antes cualquiera podía ver los mensajes
  de los clientes y el QR de WhatsApp); máximo 5 intentos de login por correo cada 15 minutos;
  el backend no arranca con claves de ejemplo.
- **Velocidad:** los mensajes de cada cliente se procesan en orden y las respuestas a distintos clientes
  ya no hacen fila entre sí.
- **IA:** modelo `openai/gpt-oss-20b` por defecto.
- **Pruebas automáticas:** 112 pruebas corren en GitHub en cada cambio (ver la pestaña *Actions*).
- **Despliegue:** este script revisa el `.env` antes de apagar nada, exporta las FAQs y confirma que
  el backend quedó sano.

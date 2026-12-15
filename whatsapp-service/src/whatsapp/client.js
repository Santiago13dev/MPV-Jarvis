/**
 * WhatsApp Client — Baileys Session Manager
 *
 * Responsabilidades:
 *  - Inicializar y mantener la sesión de WhatsApp
 *  - Gestionar el QR code
 *  - Reconexión automática con backoff exponencial
 *  - Emitir eventos al resto del sistema
 */

const {
  default: makeWASocket,
  DisconnectReason,
  useMultiFileAuthState,
  fetchLatestBaileysVersion,
  makeCacheableSignalKeyStore,
  isJidBroadcast,
  decryptPollVote,
  sha256,
  jidNormalizedUser,
  DEFAULT_CONNECTION_CONFIG,
} = require('@whiskeysockets/baileys');
const path = require('path');
const fs = require('fs');
const pino = require('pino');
const QRCode = require('qrcode');
const config = require('../config');
const webhookService = require('./webhook.service');

const logger = pino({ level: config.nodeEnv === 'production' ? 'info' : 'debug' });

// ── Estado interno del módulo ──────────────────────────────────────────────────
let sock = null;
let qrBase64 = null;
let qrGeneratedAt = null;   // timestamp del QR actual (para mostrar el vencimiento en el dashboard)
let sessionStatus = 'DISCONNECTED'; // DISCONNECTED | CONNECTING | QR_READY | CONNECTED | ERROR
let reconnectAttempts = 0;
let reconnectTimer = null;
let permanentDisconnect = false; // true after 401/403 — blocks ALL reconnects
let healthCheckInterval = null;
let lastPongTime = Date.now();
let healthProbeFailures = 0; // fallos consecutivos de la prueba activa (2 → reconectar)
let connecting = false;      // evita dos sockets a la vez (causa 440 y QR que baila)
let reset401Attempts = 0;    // límite de auto-resets por 401
let last401At = 0;
let consecutive515 = 0;

// Un QR vive 60s (Baileys baja a 20s a partir del segundo). Mantenerlo 60s
// evita el "parpadeo" cuando el usuario está apuntando con la cámara.
const QR_TTL_MS = 60_000;


// Encuestas (polls) enviadas: se guardan para poder descifrar el voto que llega después.
// La clave de cifrado viaja en el mensaje original, no en el voto.
const sentPolls = new Map(); // pollMessageId -> { name, options, jid, message, createdAt }
const POLL_TTL_MS = 24 * 60 * 60 * 1000;
const SENT_POLLS_FILE = () => path.resolve(config.sessionsDir, config.sessionName, 'sent-polls.json');

/** Recupera las encuestas enviadas antes de un reinicio (si no, el voto llega "huérfano"). */
function loadSentPolls() {
  try {
    const file = SENT_POLLS_FILE();
    if (!fs.existsSync(file)) return;
    const raw = JSON.parse(fs.readFileSync(file, 'utf8'));
    const now = Date.now();
    for (const p of raw) {
      if (!p?.id || now - (p.createdAt || 0) > POLL_TTL_MS) continue;
      sentPolls.set(p.id, {
        name: p.name,
        options: p.options || [],
        jid: p.jid,
        createdAt: p.createdAt,
        message: { messageContextInfo: { messageSecret: p.secret ? Buffer.from(p.secret, 'base64') : undefined } },
      });
    }
    logger.info({ count: sentPolls.size }, '[WA] Encuestas recuperadas del disco');
  } catch (err) {
    logger.warn({ err: err.message }, '[WA] No se pudieron cargar las encuestas guardadas');
  }
}

/** Guarda las encuestas pendientes para sobrevivir reinicios del servicio. */
function persistSentPolls() {
  try {
    const file = SENT_POLLS_FILE();
    fs.mkdirSync(path.dirname(file), { recursive: true });
    const now = Date.now();
    const out = [];
    for (const [id, p] of sentPolls) {
      if (now - p.createdAt > POLL_TTL_MS) { sentPolls.delete(id); continue; }
      const secret = p.message?.messageContextInfo?.messageSecret;
      out.push({
        id, name: p.name, options: p.options, jid: p.jid, createdAt: p.createdAt,
        secret: secret ? Buffer.from(secret).toString('base64') : null,
      });
    }
    fs.writeFileSync(file, JSON.stringify(out));
  } catch (err) {
    logger.warn({ err: err.message }, '[WA] No se pudieron guardar las encuestas');
  }
}

/** Lista sin duplicados ni vacíos. */
function uniqueCandidates(list) {
  return [...new Set((list || []).filter(Boolean).map(String))];
}

/**
 * Descifra el voto probando las variantes de JID conocidas.
 * WhatsApp (sobre todo en chats @lid) puede usar el JID con o sin dispositivo,
 * o el LID en vez del número; el AAD/la clave cambian según eso. Probamos todas
 * y devolvemos la primera que autentique correctamente.
 */
function decryptVoteAny(vote, { pollEncKey, pollMsgId, creationKey, voteMessage, stored }) {
  const meId = sock?.user?.id || '';
  const myLid = sock?.authState?.creds?.me?.lid || sock?.user?.lid || '';
  const creators = uniqueCandidates([
    creationKey?.participant,
    creationKey?.participantPn,
    creationKey?.participantAlt,
    creationKey?.remoteJid,
    stored?.jid,
    myLid,
    myLid && jidNormalizedUser(myLid),
    sock?.user?.lidJid,
    jidNormalizedUser(meId),
    meId,
  ]);
  const voters = uniqueCandidates([
    voteMessage?.key?.participant,
    voteMessage?.key?.participantAlt,
    voteMessage?.key?.senderPn,
    voteMessage?.key?.remoteJidAlt,
    voteMessage?.key?.remoteJid,
    jidNormalizedUser(voteMessage?.key?.participant || ''),
    jidNormalizedUser(voteMessage?.key?.senderPn || ''),
    jidNormalizedUser(voteMessage?.key?.remoteJid || ''),
  ]);

  let lastErr;
  for (const creator of creators) {
    for (const voter of voters) {
      try {
        const result = decryptPollVote(vote, {
          pollEncKey,
          pollCreatorJid: creator,
          pollMsgId,
          voterJid: voter,
        });
        logger.info({ creator, voter }, '[WA] Voto de encuesta descifrado');
        return result;
      } catch (err) {
        lastErr = err;
      }
    }
  }
  throw lastErr || new Error('Ninguna variante de JID descifró el voto');
}

loadSentPolls();


// ── Límites para evitar loops infinitos de reconexión ─────────────────────────
const MAX_CONFLICT_RETRIES = 5;      // Max intentos de 440 antes de cooldown largo
const CONFLICT_COOLDOWN_MS = 10 * 60 * 1000; // 10 minutos de cooldown
let conflictRetries = 0;

// ── Health check ─────────────────────────────────────────────────────────────
const HEALTH_CHECK_INTERVAL_MS = 45_000; // Ping cada 45 segundos
const HEALTH_CHECK_TIMEOUT_MS = 15_000;  // Si no responde en 15s, reconectar

// ── Getters públicos ────────────────────────────────────────────────────────────
const getStatus = () => sessionStatus;
const getQR = () => qrBase64;
const getSocket = () => sock;

/**
 * Datos del QR actual para el dashboard: cuánto le queda de vida.
 */
function getQRInfo() {
  if (!qrBase64 || !qrGeneratedAt) return { qr: null, generatedAt: null, expiresInMs: null };
  return {
    qr: qrBase64,
    generatedAt: new Date(qrGeneratedAt).toISOString(),
    expiresInMs: Math.max(0, QR_TTL_MS - (Date.now() - qrGeneratedAt)),
  };
}

/**
 * Actualiza el estado y notifica al backend via webhook
 */
async function setStatus(newStatus, extra = {}) {
  sessionStatus = newStatus;
  logger.info({ status: newStatus, ...extra }, '[WA] Status changed');
  try {
    await webhookService.notifyStatusChange({ status: newStatus, ...extra });
  } catch (err) {
    logger.warn({ err }, '[WA] Could not notify status change to backend');
  }
}

// ── Health Check: detectar socket muerto sin generar falsos positivos ────────
// No basta con mirar sock.ws.isOpen: cuando WhatsApp cierra la conexión por su lado
// (códigos 428/500, red móvil caída, etc.) el socket puede seguir "abierto" para el
// cliente y el bot queda mudo pero el dashboard sigue diciendo CONNECTED.
// Por eso se hace una prueba activa al servidor (onWhatsApp) con timeout.
const HEALTH_PROBE_TIMEOUT_MS = 15_000;

function startHealthCheck() {
  stopHealthCheck();
  lastPongTime = Date.now();
  healthProbeFailures = 0;
  healthCheckInterval = setInterval(async () => {
    if (sessionStatus !== 'CONNECTED') return;
    if (!sock) {
      logger.error('[WA] Estado CONNECTED sin socket — reconectando');
      await forceReconnect('SOCKET_MISSING');
      return;
    }

    const isOpen = typeof sock.ws?.isOpen === 'boolean' ? sock.ws.isOpen : true;
    if (!isOpen) {
      logger.error('[WA] Socket cerrado internamente — reconectando');
      await forceReconnect('SOCKET_CLOSED');
      return;
    }

    // Prueba activa: si el servidor no responde en 15s, el socket está zombi.
    try {
      const ownNumber = (sock.user?.id || '').split(':')[0];
      const jid = ownNumber ? `${ownNumber}@s.whatsapp.net` : null;
      if (!jid) throw new Error('sin número propio');

      const result = await Promise.race([
        sock.onWhatsApp(jid),
        new Promise((_, reject) =>
          setTimeout(() => reject(new Error('sin respuesta del servidor (15s)')), HEALTH_PROBE_TIMEOUT_MS)
        ),
      ]);
      if (!Array.isArray(result)) throw new Error('respuesta inválida');
      lastPongTime = Date.now();
      healthProbeFailures = 0;
    } catch (err) {
      healthProbeFailures++;
      logger.warn(
        { err: err?.message, intentos: healthProbeFailures },
        '[WA] La conexión no responde'
      );
      // Dos fallos seguidos (≈90s) para no reconectar por un hipo de red puntual.
      if (healthProbeFailures >= 2) {
        await forceReconnect('HEALTH_PROBE_FAILED');
      }
    }
  }, HEALTH_CHECK_INTERVAL_MS);
}

function stopHealthCheck() {
  if (healthCheckInterval) {
    clearInterval(healthCheckInterval);
    healthCheckInterval = null;
  }
}

// Perro guardián independiente del socket: si el estado dice CONNECTED pero el
// health check dejó de dar señales (o nunca arrancó), fuerza una reconexión.
setInterval(() => {
  if (permanentDisconnect) return;
  if (sessionStatus !== 'CONNECTED') return;
  if (!sock) {
    forceReconnect('WATCHDOG_NO_SOCKET').catch(() => {});
    return;
  }
  if (Date.now() - lastPongTime > 3 * 60 * 1000) {
    forceReconnect('WATCHDOG_STALE').catch(() => {});
  }
}, 60_000);

async function forceReconnect(reason) {
  logger.warn({ reason }, '[WA] Force reconnect triggered');
  stopHealthCheck();
  try {
    if (sock) { try { await sock.end(); } catch (_) {} }
    sock = null;
  } catch (_) {}
  await setStatus('ERROR', { error: reason });
  // Reconectar inmediatamente
  if (reconnectTimer) clearTimeout(reconnectTimer);
  reconnectTimer = setTimeout(connect, 3000);
}

// ── Respaldo de credenciales antes de descartarlas ───────────────────────────
// Al recibir un 401 (o al pedir "Reiniciar sesión") se borran las credenciales para
// generar un QR nuevo. Antes se guarda una copia: si el 401 fue un fallo pasajero
// (red, corte de WhatsApp), el archivo queda para inspeccionarlo o restaurarlo.
// Se conservan solo las 3 copias más recientes para no llenar el volumen.
const MAX_SESSION_BACKUPS = 3;

function backupSessionsDir(sessionsPath, tag) {
  if (!fs.existsSync(sessionsPath)) return null;
  try {
    const hasCreds = fs.existsSync(path.join(sessionsPath, 'creds.json'));
    if (!hasCreds) {
      fs.rmSync(sessionsPath, { recursive: true, force: true });
      return null;
    }
    const backup = `${sessionsPath}.bak-${tag}-${Date.now()}`;
    fs.renameSync(sessionsPath, backup);
    logger.warn({ backup }, '[WA] Credenciales respaldadas antes de pedir un QR nuevo');

    const dir = path.dirname(sessionsPath);
    const prefix = `${path.basename(sessionsPath)}.bak-`;
    fs.readdirSync(dir)
      .filter(name => name.startsWith(prefix))
      .sort()
      .reverse()
      .slice(MAX_SESSION_BACKUPS)
      .forEach(name => {
        try {
          fs.rmSync(path.join(dir, name), { recursive: true, force: true });
        } catch (_) {}
      });
    return backup;
  } catch (err) {
    logger.warn({ err: err?.message }, '[WA] No se pudo respaldar la sesión — se descarta');
    try { fs.rmSync(sessionsPath, { recursive: true, force: true }); } catch (_) {}
    return null;
  }
}

// ── Aviso de desconexión ─────────────────────────────────────────────────────
// Antes se enviaba al backend un webhook con status DISCONNECTED. Eso pisaba el
// estado real (CONNECTING/RECONNECTING) y el backend no usa `alert` para nada.
// El estado se informa con setStatus(), así que aquí solo se registra el motivo.
function notifyAdminDisconnect(reason) {
  logger.warn({ reason }, '[WA] Conexión caída — se intentará reconectar automáticamente');
}

/**
 * Inicializa (o reinicia) la conexión de WhatsApp
 */
async function connect() {
  if (permanentDisconnect) {
    logger.warn('[WA] permanentDisconnect active — aborting connect()');
    return;
  }

  // Nunca abrir un segundo socket: dos conexiones con el mismo número producen
  // 440 (connection replaced) y un QR que se invalida solo ("se desconecta y se reconecta").
  if (connecting) {
    logger.warn('[WA] connect() ya está en curso — se ignora la llamada duplicada');
    return;
  }
  const socketOpen = sock && (typeof sock.ws?.isOpen === 'boolean' ? sock.ws.isOpen : true);
  if (sock && socketOpen && sessionStatus === 'CONNECTED') {
    logger.info('[WA] Ya hay una sesión conectada — connect() omitido');
    return;
  }

  connecting = true;
  try {
    // Cerrar explícitamente el socket anterior (QR viejo o reconexión) antes de crear otro
    if (sock) {
      try { await sock.end(undefined); } catch (_) {}
      sock = null;
    }

    await setStatus('CONNECTING');

    const sessionsPath = path.resolve(config.sessionsDir, config.sessionName);
    logger.info({ sessionsPath }, '[WA] Loading auth state...');

    let state, saveCreds;
    try {
      const authState = await Promise.race([
        useMultiFileAuthState(sessionsPath),
        new Promise((_, reject) => setTimeout(() => reject(new Error('Auth state load timeout')), 15_000)),
      ]);
      state = authState.state;
      saveCreds = authState.saveCreds;
      logger.info('[WA] Auth state loaded');
    } catch (err) {
      logger.error({ err: err.message, sessionsPath }, '[WA] Failed to load auth state');
      await setStatus('ERROR', { error: `Auth state failed: ${err.message}` });
      return;
    }

    // Fetch latest version with timeout — si falla la red se usa la versión que trae Baileys
    // (una versión vieja fija hace que WhatsApp rechace la conexión con 405)
    const FALLBACK_VERSION = DEFAULT_CONNECTION_CONFIG?.version || [2, 3000, 1043857760];
    let version;
    try {
      const result = await Promise.race([
        fetchLatestBaileysVersion(),
        new Promise((_, reject) => setTimeout(() => reject(new Error('Version fetch timeout')), 10_000)),
      ]);
      version = result.version;
    } catch (err) {
      logger.warn({ err: err.message }, '[WA] Failed to fetch Baileys version — using fallback');
      version = FALLBACK_VERSION;
    }

    logger.info({ version }, '[WA] Baileys version');

    sock = makeWASocket({
      version,
      logger: pino({ level: config.nodeEnv === 'production' ? 'warn' : 'silent' }),
      auth: {
        creds: state.creds,
        keys: makeCacheableSignalKeyStore(state.keys, pino({ level: config.nodeEnv === 'production' ? 'warn' : 'silent' })),
      },
      // Configuraciones para reducir probabilidad de baneo
      defaultQueryTimeoutMs: 60_000,
      keepAliveIntervalMs: 25_000, // Reducido de 30s a 25s para mayor estabilidad
      retryRequestDelayMs: 2_000,
      // Cada QR vive 60s (Baileys usa 20s para los siguientes por defecto):
      // así alcanzas a escanear sin que cambie a mitad de camino.
      qrTimeout: QR_TTL_MS,
      // Ignorar mensajes de broadcast/estado
      shouldIgnoreJid: jid => isJidBroadcast(jid),
    });

    // Referencia al socket de ESTA conexión: los eventos de sockets viejos se ignoran
    const currentSock = sock;

    // ── Event Listeners ─────────────────────────────────────────────────────────

    sock.ev.on('creds.update', saveCreds);

    sock.ev.on('connection.update', async (update) => {
      if (currentSock !== sock) {
        logger.debug('[WA] Evento de un socket antiguo — ignorado');
        return;
      }

      const { connection, lastDisconnect, qr } = update;

      // QR code disponible
      if (qr) {
        try {
          qrBase64 = await QRCode.toDataURL(qr);
          qrGeneratedAt = Date.now();
          await setStatus('QR_READY', { qrCode: qrBase64 });
          logger.info('[WA] QR code generated — waiting for scan');
        } catch (err) {
          logger.error({ err }, '[WA] Failed to generate QR base64');
        }
      }

      // Conexión establecida
      if (connection === 'open') {
        qrBase64 = null;
        qrGeneratedAt = null;
        reconnectAttempts = 0;
        conflictRetries = 0;
        consecutive515 = 0;
        reset401Attempts = 0;
        lastPongTime = Date.now();
        const phoneNumber = sock.user?.id?.split(':')[0] || 'unknown';
        await setStatus('CONNECTED', { phoneNumber });
        logger.info({ phoneNumber }, '[WA] Connected successfully');
        // Iniciar health check para mantener viva la conexión
        startHealthCheck();
      }

      // Conexión cerrada
      if (connection === 'close') {
        const statusCode = lastDisconnect?.error?.output?.statusCode;
        stopHealthCheck();

        logger.warn({ statusCode }, '[WA] Connection closed');

        // Soltar SIEMPRE el socket muerto antes de nada. Si se deja la referencia,
        // connect() cree que la sesión sigue viva ("Ya hay una sesión conectada")
        // y el bot queda mudo para siempre con el dashboard en CONNECTED.
        const deadSock = sock;
        sock = null;
        qrBase64 = null;
        qrGeneratedAt = null;
        try { deadSock?.end(undefined); } catch (_) {}

        // El estado real deja de ser CONNECTED de inmediato (y así connect() no se omite).
        await setStatus('CONNECTING', { reason: `RECONNECT_${statusCode || 'UNKNOWN'}` });

        // Aviso (solo log): el estado real ya se informó con setStatus('CONNECTING')
        notifyAdminDisconnect(`Code: ${statusCode || 'unknown'}`);

        // 401 = Logged Out — credenciales inválidas. Se regenera el QR, pero con límite:
        // si WhatsApp sigue cerrando la sesión, reintentar en bucle empeora el bloqueo.
        if (statusCode === DisconnectReason.loggedOut) {
          const now = Date.now();
          if (now - last401At > 15 * 60 * 1000) reset401Attempts = 0;
          last401At = now;
          reset401Attempts++;

          if (reset401Attempts > 2) {
            permanentDisconnect = true;
            if (sock) { try { await sock.end(); } catch (_) {} }
            sock = null;
            await setStatus('ERROR', {
              error: 'Sesión cerrada por WhatsApp (401) repetidamente. Espera 1-2 h y usa "Reiniciar sesión".',
            });
            logger.error('[WA] 401 repetido — se detienen los reintentos automáticos');
            return;
          }

          logger.warn({ reset401Attempts }, '[WA] Session logged out (401) — auto-resetting sessions');
          if (sock) { try { await sock.end(); } catch (_) {} }
          sock = null;
          // Respaldar y descartar credenciales stale para generar un QR fresco
          const sessionsPath = path.resolve(config.sessionsDir, config.sessionName);
          backupSessionsDir(sessionsPath, '401');
          qrBase64 = null;
          qrGeneratedAt = null;
          await setStatus('QR_READY', { reason: 'AUTO_RESET_401' });
          if (reconnectTimer) clearTimeout(reconnectTimer);
          reconnectTimer = setTimeout(connect, 5000);
          return;
        }

        // 403 = Forbidden — número baneado, no reconectar
        if (statusCode === 403) {
          permanentDisconnect = true;
          if (reconnectTimer) clearTimeout(reconnectTimer);
          reconnectTimer = null;
          if (sock) { try { await sock.end(); } catch (_) {} }
          sock = null;
          await setStatus('ERROR', { error: 'Number may be banned (403)' });
          logger.error('[WA] Number may be banned — not reconnecting');
          return;
        }

        // 440 = Connection Replaced — otro dispositivo/servidor usó el mismo número
        if (statusCode === 440) {
          conflictRetries++;
          if (sock) { try { await sock.end(); } catch (_) {} }
          sock = null;
          qrBase64 = null;
          qrGeneratedAt = null;
          if (conflictRetries >= MAX_CONFLICT_RETRIES) {
            // Demasiados conflictos — cooldown largo para evitar loop infinito
            logger.error({ conflictRetries }, '[WA] Too many conflicts — entering 10 min cooldown');
            await setStatus('ERROR', {
              error: 'Ese número se está usando en otro lado (WhatsApp Web, otro celular o el servidor de producción). Desvincula los otros dispositivos y reintenta.',
            });
            if (reconnectTimer) clearTimeout(reconnectTimer);
            reconnectTimer = setTimeout(() => {
              conflictRetries = 0;
              connect();
            }, CONFLICT_COOLDOWN_MS);
            return;
          }
          const delay = Math.min(30_000 * conflictRetries, 120_000); // 30s, 60s, 90s, 120s max
          logger.warn({ conflictRetries, delayMs: delay }, '[WA] Connection replaced — waiting before retry');
          if (reconnectTimer) clearTimeout(reconnectTimer);
          reconnectTimer = setTimeout(connect, delay);
          return;
        }

        // 515 = "restart required": ocurre justo después de escanear el QR.
        // Las credenciales YA quedaron guardadas, así que se reconecta de inmediato
        // (antes se esperaban 3 minutos y parecía que el escaneo había fallado).
        if (statusCode === 515) {
          consecutive515++;
          if (sock) { try { await sock.end(); } catch (_) {} }
          sock = null;
          qrBase64 = null;
          qrGeneratedAt = null;

          if (consecutive515 >= 3) {
            logger.error({ consecutive515 }, '[WA] 515 repetido — pausa de 3 min');
            await setStatus('ERROR', { error: 'WhatsApp cortó la conexión (515). Reintentando en 3 min.' });
            if (reconnectTimer) clearTimeout(reconnectTimer);
            reconnectTimer = setTimeout(() => {
              consecutive515 = 0;
              connect();
            }, 3 * 60 * 1000);
            return;
          }

          logger.warn({ consecutive515 }, '[WA] Restart required (515) — reconectando en 3s con las credenciales guardadas');
          await setStatus('CONNECTING', { reason: 'RESTART_515' });
          if (reconnectTimer) clearTimeout(reconnectTimer);
          reconnectTimer = setTimeout(connect, 3000);
          return;
        }

        // 408 = timeout / el QR se agotó: reintento rápido, sin backoff (no cuenta como fallo)
        if (statusCode === DisconnectReason.timedOut) {
          logger.info('[WA] QR expirado o timeout de red — generando uno nuevo en 2s');
          if (sock) { try { await sock.end(); } catch (_) {} }
          sock = null;
          await setStatus('QR_READY', { reason: 'QR_EXPIRED' });
          if (reconnectTimer) clearTimeout(reconnectTimer);
          reconnectTimer = setTimeout(connect, 2000);
          return;
        }

        // Cualquier otro código: reconectar con backoff
        scheduleReconnect();
      }
    });

    // Mensajes entrantes
    sock.ev.on('messages.upsert', async ({ messages, type }) => {
      if (type !== 'notify') return;

      for (const msg of messages) {
        // Ignorar mensajes propios y de estado
        if (msg.key.fromMe) continue;
        if (msg.key.remoteJid === 'status@broadcast') continue;

        // Voto de una encuesta (poll): Baileys 6.7 no lo procesa solo, así que lo desciframos
        // con la copia del poll que enviamos y lo reenviamos al backend como texto.
        const pollUpdate = msg.message?.pollUpdateMessage;
        if (pollUpdate) {
          const pollId = pollUpdate.pollCreationMessageKey?.id;
          const stored = pollId ? sentPolls.get(pollId) : null;
          try {
            if (!stored) {
              // Encuesta anterior a un reinicio del servicio: no se puede descifrar el voto.
              logger.warn({ pollId }, '[WA] Voto de encuesta desconocida — se pide la respuesta por texto');
              await askToTypeAnswer(msg.key.remoteJid, null);
              continue;
            }

            const pollEncKey = stored.message?.messageContextInfo?.messageSecret
              || stored.messageContextInfo?.messageSecret;

            if (!pollEncKey) {
              logger.warn({ pollId }, '[WA] Encuesta sin clave de cifrado — no se puede descifrar');
              await askToTypeAnswer(msg.key.remoteJid, stored);
              continue;
            }

            const vote = decryptVoteAny(pollUpdate.vote, {
              pollEncKey,
              pollMsgId: pollId,
              creationKey: pollUpdate.pollCreationMessageKey,
              voteMessage: msg,
              stored,
            });

            const hashToOption = new Map(
              stored.options.map(o => [sha256(Buffer.from(o)).toString(), o])
            );
            const selected = (vote.selectedOptions || [])
              .map(o => hashToOption.get(o.toString()))
              .filter(Boolean);
            if (selected.length > 0) {
              const fake = { ...msg, message: { conversation: selected.join(', ') } };
              await webhookService.forwardIncomingMessage(fake, sock);
              logger.info({ pollId, selected }, '[WA] Voto de encuesta reenviado al backend');
            } else {
              logger.warn({ pollId }, '[WA] Voto sin opción reconocida');
              await askToTypeAnswer(msg.key.remoteJid, stored);
            }
          } catch (err) {
            logger.warn(
              {
                err: err.message,
                msgId: msg.key.id,
                pollId,
                creationKey: pollUpdate.pollCreationMessageKey,
                voteKey: msg.key,
                me: { id: sock?.user?.id, lid: sock?.authState?.creds?.me?.lid },
              },
              '[WA] No se pudo descifrar el voto de la encuesta',
            );
            await askToTypeAnswer(msg.key.remoteJid, stored);
          }
          continue;
        }

        try {
          await webhookService.forwardIncomingMessage(msg, sock);
        } catch (err) {
          logger.error({ err, msgId: msg.key.id }, '[WA] Failed to forward message to backend');
        }
      }
    });

    // Actualizaciones de estado de mensajes (sent/delivered/read)
    sock.ev.on('messages.update', async (updates) => {
      for (const update of updates) {
        if (update.update.status) {
          try {
            await webhookService.notifyMessageStatusUpdate({
              waMessageId: update.key.id,
              status: update.update.status,
            });
          } catch (err) {
            logger.warn({ err }, '[WA] Failed to forward status update');
          }
        }
      }
    });

  } catch (err) {
    logger.error({ err }, '[WA] Fatal error during connect()');
    await setStatus('ERROR', { error: err.message });
    scheduleReconnect();
  } finally {
    connecting = false;
  }
}

/**
 * Reconexión con backoff exponencial
 * Delay = min(base * 2^intentos, 60 segundos)
 * Después de max intentos, espera 5 minutos y reinicia el contador
 */
function scheduleReconnect() {
  if (permanentDisconnect) {
    logger.warn('[WA] Permanent disconnect active — skipping reconnect');
    return;
  }

  if (reconnectAttempts >= config.maxReconnectAttempts) {
    logger.warn('[WA] Max attempts reached — cooldown 2 min before retrying');
    setStatus('ERROR', { error: 'Reconnecting after cooldown' });
    // Después de 2 minutos, reiniciar contador y volver a intentar
    if (reconnectTimer) clearTimeout(reconnectTimer);
    reconnectTimer = setTimeout(() => {
      reconnectAttempts = 0;
      connect();
    }, 2 * 60 * 1000);
    return;
  }

  const delay = Math.min(
    config.reconnectBaseDelayMs * Math.pow(2, reconnectAttempts),
    60_000
  );
  reconnectAttempts++;

  logger.info({ attempt: reconnectAttempts, delayMs: delay }, '[WA] Scheduling reconnect');
  if (reconnectTimer) clearTimeout(reconnectTimer);
  reconnectTimer = setTimeout(connect, delay);
}

/**
 * Desconectar manualmente (logout)
 */
async function disconnect() {
  if (reconnectTimer) clearTimeout(reconnectTimer);
  reconnectTimer = null;

  if (sock) {
    try {
      await sock.logout();
    } catch (err) {
      // El socket ya estaba cerrado (p. ej. el teléfono perdió la conexión): no es un error
      // para el usuario. Cerramos a la fuerza y seguimos limpiando el estado.
      logger.warn({ reason: err?.message }, '[WA] logout() failed — closing socket anyway');
      try { sock.end(undefined); } catch (_) {}
    }
    sock = null;
  }

  stopHealthCheck();
  qrBase64 = null;
  qrGeneratedAt = null;
  consecutive515 = 0;
  reset401Attempts = 0;
  last401At = 0;
  permanentDisconnect = false;

  await setStatus('DISCONNECTED', { reason: 'MANUAL' });
  logger.info('[WA] Disconnected manually');
}

/**
 * Apagado del contenedor (deploy, reinicio del servidor): cierra el socket SIN cerrar la sesión.
 * Antes se llamaba disconnect(), que hace logout(): WhatsApp desvinculaba el dispositivo en cada
 * reinicio y había que volver a escanear el QR.
 */
async function shutdown() {
  permanentDisconnect = true; // que ningún temporizador vuelva a conectar mientras se apaga
  if (reconnectTimer) clearTimeout(reconnectTimer);
  reconnectTimer = null;
  stopHealthCheck();
  if (sock) {
    try { sock.end(undefined); } catch (_) {}
    sock = null;
  }
  logger.info('[WA] Socket cerrado por apagado; la sesión queda guardada para el próximo arranque');
}

/**
 * Resetear sesión — borra credenciales y reconecta con QR nuevo
 */
async function resetSession() {
  try {
    // Limpiar TODO el estado primero
    stopHealthCheck();
    permanentDisconnect = false;
    if (reconnectTimer) clearTimeout(reconnectTimer);
    reconnectTimer = null;
    reconnectAttempts = 0;
    conflictRetries = 0;
    consecutive515 = 0;
    reset401Attempts = 0;
    last401At = 0;

    // Cerrar socket actual si existe
    if (sock) {
      try { await sock.logout(); } catch (_) {}
      try { await sock.end(); } catch (_) {}
      sock = null;
    }

    // Respaldar y borrar la carpeta de credenciales de sesión
    const sessionsPath = path.resolve(config.sessionsDir, config.sessionName);
    backupSessionsDir(sessionsPath, 'reset');

    qrBase64 = null;
    qrGeneratedAt = null;
    await setStatus('DISCONNECTED', { reason: 'RESET' });
    logger.info('[WA] Session reset — waiting 5s before fresh connect');

    // Esperar 5s antes de reconectar para dar tiempo a WhatsApp a limpiar estado
    await new Promise(r => setTimeout(r, 5000));
    await connect();
  } catch (err) {
    logger.error({ err }, '[WA] Error during resetSession');
    await setStatus('ERROR', { error: err.message });
    throw err;
  }
}

/**
 * Si un voto de encuesta no se pudo leer, el cliente no recibiría respuesta alguna.
 * Se le pide que escriba su respuesta; el borrador de la reserva sigue activo en el backend.
 */
async function askToTypeAnswer(jid, stored) {
  try {
    if (!sock || sessionStatus !== 'CONNECTED' || !jid) return;
    let text = 'No pude leer tu respuesta de la encuesta 😔.\n\n';
    if (stored?.options?.length) {
      if (stored.name) text += `${stored.name}\n`;
      text += stored.options.map((o, i) => `${i + 1}. ${o}`).join('\n');
      text += '\n\nResponde con el número de la opción o escríbela con tus palabras.';
    } else {
      text += '¿Me la escribes por texto? Por ejemplo: "6 personas" o "12:30".';
    }
    await sock.sendMessage(jid, { text });
  } catch (err) {
    logger.warn({ err: err.message }, '[WA] Could not send poll fallback message');
  }
}

/**
 * Enviar mensaje de texto
 */
async function sendTextMessage(to, text) {
  if (!sock || sessionStatus !== 'CONNECTED') {
    throw new Error('WhatsApp not connected');
  }
  // Asegurar formato JID correcto: 573001234567@s.whatsapp.net
  const jid = to.includes('@') ? to : `${to}@s.whatsapp.net`;

  // Delay humanizado (1-3 segundos) para reducir detección de bot
  const humanDelay = 1000 + Math.random() * 2000;
  await new Promise(r => setTimeout(r, humanDelay));

  await sock.sendPresenceUpdate('composing', jid);
  await new Promise(r => setTimeout(r, 800 + Math.random() * 700));
  await sock.sendPresenceUpdate('paused', jid);

  const result = await sock.sendMessage(jid, { text });
  logger.info({ to: jid, msgId: result.key.id }, '[WA] Text message sent');
  return result;
}

/**
 * Enviar encuesta (poll) de WhatsApp.
 * Guarda el mensaje original para poder descifrar el voto cuando llegue.
 */
async function sendPollMessage(to, name, values, selectableCount = 1) {
  if (!sock || sessionStatus !== 'CONNECTED') {
    throw new Error('WhatsApp not connected');
  }
  if (!Array.isArray(values) || values.length < 2) {
    throw new Error('A poll needs at least 2 options');
  }
  const jid = to.includes('@') ? to : `${to}@s.whatsapp.net`;
  const result = await sock.sendMessage(jid, {
    poll: { name, values, selectableCount: Math.max(1, Math.min(selectableCount, values.length)) },
  });
  sentPolls.set(result.key.id, {
    name,
    message: result.message,
    messageContextInfo: result.messageContextInfo,
    options: values,
    jid,
    createdAt: Date.now(),
  });
  persistSentPolls();
  logger.info({ to: jid, msgId: result.key.id, options: values.length }, '[WA] Poll sent');
  return result;
}

/**
 * Enviar imagen
 */
async function sendImageMessage(to, imageUrl, caption = '') {
  if (!sock || sessionStatus !== 'CONNECTED') throw new Error('WhatsApp not connected');
  const jid = to.includes('@') ? to : `${to}@s.whatsapp.net`;
  const result = await sock.sendMessage(jid, {
    image: { url: imageUrl },
    caption,
  });
  logger.info({ to: jid, msgId: result.key.id }, '[WA] Image message sent');
  return result;
}

/**
 * Enviar documento/PDF
 * Si docUrl es una ruta local (empieza con / o file://), lee de disco.
 * Si es URL HTTP, descarga primero.
 */
async function sendDocumentMessage(to, docUrl, filename, mimetype = 'application/pdf') {
  if (!sock || sessionStatus !== 'CONNECTED') throw new Error('WhatsApp not connected');
  const jid = to.includes('@') ? to : `${to}@s.whatsapp.net`;

  let buffer;
  const fs = require('fs');
  const path = require('path');

  if (docUrl.startsWith('/') || docUrl.startsWith('file://') || docUrl.startsWith('./')) {
    // Ruta local — leer directo del disco
    const filePath = docUrl.startsWith('file://') ? docUrl.replace('file://', '') : docUrl;
    buffer = fs.readFileSync(filePath);
  } else {
    // URL HTTP — descargar
    const axios = require('axios');
    const response = await axios.get(docUrl, { responseType: 'arraybuffer', timeout: 15000 });
    buffer = Buffer.from(response.data);
  }

  const result = await sock.sendMessage(jid, {
    document: buffer,
    fileName: filename,
    mimetype,
  });
  logger.info({ to: jid, msgId: result.key.id }, '[WA] Document sent');
  return result;
}

/**
 * Enviar un archivo que llega en base64 (comprobantes de pago para el dueño: no son públicos,
 * así que no hay URL que descargar). Imagen → foto con texto; cualquier otro tipo → documento.
 */
async function sendMediaBase64(to, base64, mimetype, filename = 'archivo', caption = '') {
  if (!sock || sessionStatus !== 'CONNECTED') throw new Error('WhatsApp not connected');
  const jid = to.includes('@') ? to : `${to}@s.whatsapp.net`;
  const buffer = Buffer.from(base64, 'base64');
  const content = String(mimetype || '').startsWith('image/')
    ? { image: buffer, caption }
    : { document: buffer, fileName: filename, mimetype: mimetype || 'application/octet-stream', caption };
  const result = await sock.sendMessage(jid, content);
  logger.info({ to: jid, msgId: result.key.id, mimetype }, '[WA] Media (base64) sent');
  return result;
}

/**
 * Enviar ubicación GPS
 */
async function sendLocationMessage(to, latitude, longitude, name = '') {
  if (!sock || sessionStatus !== 'CONNECTED') throw new Error('WhatsApp not connected');
  const jid = to.includes('@') ? to : `${to}@s.whatsapp.net`;
  const result = await sock.sendMessage(jid, {
    location: { degreesLatitude: latitude, degreesLongitude: longitude, name },
  });
  logger.info({ to: jid }, '[WA] Location sent');
  return result;
}

module.exports = {
  connect,
  disconnect,
  shutdown,
  resetSession,
  getStatus,
  getQR,
  getQRInfo,
  getSocket,
  sendTextMessage,
  sendPollMessage,
  sendImageMessage,
  sendDocumentMessage,
  sendMediaBase64,
  sendLocationMessage,
};

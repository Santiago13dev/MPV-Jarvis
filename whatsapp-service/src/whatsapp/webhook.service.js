/**
 * Webhook Service
 * Responsabilidad: comunicar eventos del WhatsApp Service → Spring Boot Backend
 */

const axios = require('axios');
const { downloadMediaMessage } = require('@whiskeysockets/baileys');
const config = require('../config');
const pino = require('pino');

const logger = pino({ level: config.nodeEnv === 'production' ? 'info' : 'debug' });

// Cliente HTTP con timeout y headers por defecto
const httpClient = axios.create({
  baseURL: config.backendUrl,
  timeout: 10_000,
  headers: {
    'Content-Type': 'application/json',
    'X-Webhook-Secret': config.webhookSecret,
  },
});

// ── Comprobantes de pago (imagen / PDF) ───────────────────────────────────────
// Solo se descargan y reenvían imágenes y PDFs (posibles comprobantes). El backend los guarda en disco
// y los asocia a la reserva pendiente de pago del cliente.
const MAX_AUDIO_SECONDS = 180; // notas de voz de hasta 3 minutos se transcriben
const MAX_MEDIA_BYTES = 8 * 1024 * 1024; // el backend acepta hasta 10 MB; base64 añade ~33 %
const ALLOWED_MEDIA_MIME = new Set([
  'image/jpeg',
  'image/jpg',
  'image/png',
  'image/webp',
  'application/pdf',
]);

/**
 * Extrae el contenido de texto de un mensaje de Baileys
 * Maneja los distintos tipos de mensaje
 */
function extractMessageContent(msg) {
  const messageContent = msg.message;
  if (!messageContent) return { text: null, type: 'UNKNOWN' };

  if (messageContent.conversation) {
    return { text: messageContent.conversation, type: 'TEXT' };
  }
  if (messageContent.extendedTextMessage?.text) {
    return { text: messageContent.extendedTextMessage.text, type: 'TEXT' };
  }
  if (messageContent.imageMessage) {
    return {
      text: messageContent.imageMessage.caption || '',
      type: 'IMAGE',
      mimeType: messageContent.imageMessage.mimetype,
      fileLength: Number(messageContent.imageMessage.fileLength || 0),
    };
  }
  if (messageContent.videoMessage) {
    return { text: messageContent.videoMessage.caption || '', type: 'VIDEO' };
  }
  if (messageContent.audioMessage) {
    return {
      text: null,
      type: 'AUDIO',
      mimeType: messageContent.audioMessage.mimetype,
      fileLength: Number(messageContent.audioMessage.fileLength || 0),
      seconds: Number(messageContent.audioMessage.seconds || 0),
    };
  }
  if (messageContent.documentMessage) {
    return {
      text: messageContent.documentMessage.caption || '',
      type: 'DOCUMENT',
      mimeType: messageContent.documentMessage.mimetype,
      fileLength: Number(messageContent.documentMessage.fileLength || 0),
    };
  }
  if (messageContent.locationMessage) {
    return { text: null, type: 'LOCATION', location: messageContent.locationMessage };
  }
  if (messageContent.stickerMessage) {
    return { text: null, type: 'STICKER' };
  }

  return { text: null, type: 'UNKNOWN' };
}

/**
 * Descarga el adjunto si es una imagen/PDF razonable. Devuelve { mediaBase64, mediaMimeType } o {}.
 * Cualquier fallo es no crítico: el mensaje se reenvía igual y el backend lo deriva a un asesor.
 */
async function downloadReceiptMedia(msg, sock, { type, mimeType, fileLength, seconds }) {
  if (type !== 'IMAGE' && type !== 'DOCUMENT' && type !== 'AUDIO') return {};

  const mime = (mimeType || '').split(';')[0].trim().toLowerCase();
  if (type === 'AUDIO') {
    // Notas de voz: el backend las transcribe para entenderlas como texto. Las muy largas no.
    if (seconds && seconds > MAX_AUDIO_SECONDS) {
      logger.info({ seconds }, '[Webhook] Voice note too long — skipping download');
      return {};
    }
  } else if (!ALLOWED_MEDIA_MIME.has(mime)) {
    logger.debug({ mime }, '[Webhook] Attachment type not eligible as receipt — skipping download');
    return {};
  }
  if (fileLength && fileLength > MAX_MEDIA_BYTES) {
    logger.warn({ fileLength }, '[Webhook] Attachment too large — skipping download');
    return {};
  }

  try {
    const buffer = await downloadMediaMessage(
      msg,
      'buffer',
      {},
      {
        logger,
        reuploadRequest: sock ? sock.updateMediaMessage : undefined,
      },
    );
    if (!buffer || buffer.length === 0 || buffer.length > MAX_MEDIA_BYTES) {
      logger.warn({ size: buffer ? buffer.length : 0 }, '[Webhook] Downloaded attachment empty or too large');
      return {};
    }
    return { mediaBase64: buffer.toString('base64'), mediaMimeType: mime === 'image/jpg' ? 'image/jpeg' : mime };
  } catch (err) {
    logger.warn({ err: err.message, msgId: msg.key.id }, '[Webhook] Could not download attachment');
    return {};
  }
}

/**
 * Texto del mensaje al que se está respondiendo (deslizar → responder). El dueño lo usa para elegir
 * a qué cliente va su respuesta: el aviso citado trae "Chat #12".
 */
function extractQuotedText(msg) {
  const m = msg.message || {};
  const ctx = m.extendedTextMessage?.contextInfo
    || m.imageMessage?.contextInfo
    || m.videoMessage?.contextInfo
    || m.documentMessage?.contextInfo;
  const q = ctx?.quotedMessage;
  if (!q) return null;
  const text = q.conversation
    || q.extendedTextMessage?.text
    || q.imageMessage?.caption
    || q.documentMessage?.caption
    || null;
  return text ? String(text).slice(0, 1000) : null;
}

/**
 * Número real del remitente. Cuando WhatsApp oculta el número (JID "@lid"), Baileys lo trae en
 * campos alternos; sin esto el backend no reconoce al dueño cuando escribe desde su celular.
 */
function extractSenderPhone(msg) {
  const key = msg.key || {};
  const candidates = [key.remoteJid, key.senderPn, key.remoteJidAlt, key.participantPn, key.participantAlt];
  for (const jid of candidates) {
    if (jid && typeof jid === 'string' && jid.endsWith('@s.whatsapp.net')) {
      return jid.split('@')[0].split(':')[0];
    }
  }
  return null;
}

/**
 * Reenvía mensaje entrante de WhatsApp → Spring Boot
 * @param msg  mensaje de Baileys
 * @param sock socket de Baileys (necesario para descargar adjuntos)
 */
async function forwardIncomingMessage(msg, sock) {
  const extracted = extractMessageContent(msg);
  const { text, type, location } = extracted;

  const remoteJid = msg.key.remoteJid;
  const phone = remoteJid
    .replace('@s.whatsapp.net', '')
    .replace('@c.us', '')
    .replace('@lid', '');

  const media = await downloadReceiptMedia(msg, sock, extracted);

  const payload = {
    waMessageId: msg.key.id,
    phone,
    remoteJid,
    senderPhone: extractSenderPhone(msg),
    quotedText: extractQuotedText(msg),
    displayName: msg.pushName || null,
    content: text,
    messageType: type,
    location: location || null,
    timestamp: msg.messageTimestamp
      ? new Date(Number(msg.messageTimestamp) * 1000).toISOString()
      : new Date().toISOString(),
    ...media,
  };

  // No loguear el adjunto (base64 enorme y dato sensible)
  await postIncoming(payload);
}

/**
 * Envía al backend un mensaje ya normalizado (usado por proveedores que no son Baileys).
 */
async function forwardExternalMessage(payload) {
  await postIncoming(payload);
}

/**
 * POST común: WhatsApp Service → Spring Boot
 */
// Si el backend está reiniciando (deploy, actualización) el mensaje no se pierde: se reintenta
// durante ~4 minutos. El backend ignora duplicados por waMessageId, así que reintentar es seguro.
const RETRY_DELAYS_MS = [3_000, 6_000, 12_000, 20_000, 40_000, 60_000, 90_000];

function isRetryable(err) {
  const status = err?.response?.status;
  return !status || status >= 500 || status === 429;   // sin respuesta (caído / timeout) o error del servidor
}

async function postIncoming(payload, attempt = 0) {
  try {
    await postIncomingOnce(payload);
  } catch (err) {
    if (isRetryable(err) && attempt < RETRY_DELAYS_MS.length) {
      const delay = RETRY_DELAYS_MS[attempt];
      logger.warn(
        { phone: payload.phone, attempt: attempt + 1, delayMs: delay, err: err?.message },
        '[Webhook] El backend no respondió — se reintenta el mensaje',
      );
      setTimeout(() => {
        postIncoming(payload, attempt + 1).catch(() => {});
      }, delay);
      return;
    }
    throw err;
  }
}

async function postIncomingOnce(payload) {
  const { mediaBase64, ...loggable } = payload;
  logger.debug({ payload: loggable, hasMedia: !!mediaBase64 }, '[Webhook] Forwarding incoming message to backend');

  const response = await httpClient.post('/api/webhook/message', payload, {
    // Con adjunto el POST puede ser de varios MB: más tiempo y sin el límite por defecto de 10 MB
    timeout: mediaBase64 ? 30_000 : 10_000,
    maxBodyLength: Infinity,
    maxContentLength: Infinity,
  });
  logger.info(
    { status: response.status, phone: payload.phone, hasMedia: !!mediaBase64 },
    '[Webhook] Message forwarded successfully',
  );
}

/**
 * Notifica cambio de estado de sesión al backend
 */
async function notifyStatusChange(statusPayload) {
  const response = await httpClient.post('/api/webhook/session-status', statusPayload);
  logger.info({ status: response.status }, '[Webhook] Session status notified');
}

/**
 * Notifica actualización de estado de un mensaje (sent/delivered/read)
 */
async function notifyMessageStatusUpdate(update) {
  try {
    await httpClient.post('/api/webhook/message-status', update);
  } catch (err) {
    // No crítico, ignorar
    logger.warn({ err, update }, '[Webhook] Failed to notify message status update');
  }
}

module.exports = {
  forwardIncomingMessage,
  forwardExternalMessage,
  notifyStatusChange,
  notifyMessageStatusUpdate,
  // expuestas para pruebas
  extractQuotedText,
  extractSenderPhone,
};

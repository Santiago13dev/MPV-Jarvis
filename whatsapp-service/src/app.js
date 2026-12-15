/**
 * WhatsApp Service — Express App Entry Point
 */

require('dotenv').config();
const express = require('express');
const pino = require('pino');
const config = require('./config');
const waClient = require('./whatsapp/provider');
const sessionRoutes = require('./routes/session.routes');
const messageRoutes = require('./routes/message.routes');
const twilioRoutes = require('./routes/twilio.routes');

const logger = pino({
  level: config.nodeEnv === 'production' ? 'info' : 'debug',
  transport: config.nodeEnv !== 'production' ? { target: 'pino-pretty' } : undefined,
});

const app = express();
// 15 MB: un comprobante de 8 MB en base64 pesa ~11 MB (POST /messages/send/media)
app.use(express.json({ limit: '15mb' }));
// Twilio envía los webhooks como application/x-www-form-urlencoded
app.use(express.urlencoded({ extended: false, limit: '2mb' }));

// ── Health check ────────────────────────────────────────────────────────────────
app.get('/health', (req, res) => {
  res.json({
    service: 'whatsapp-service',
    provider: config.provider,
    status: 'UP',
    waStatus: waClient.getStatus(),
    timestamp: new Date().toISOString(),
  });
});

// ── Routes ──────────────────────────────────────────────────────────────────────
app.use('/session', sessionRoutes);
app.use('/messages', messageRoutes);
if (config.provider === 'twilio') {
  app.use('/', twilioRoutes);
}

// ── Global Error Handler ────────────────────────────────────────────────────────
app.use((err, req, res, _next) => {
  logger.error({ err }, 'Unhandled error');
  res.status(500).json({ error: 'Internal Server Error', message: err.message });
});

// ── Start ────────────────────────────────────────────────────────────────────────
app.listen(config.port, async () => {
  logger.info({ port: config.port, provider: config.provider }, '🚀 WhatsApp Service started');

  if (config.provider === 'twilio') {
    logger.info('[Twilio] Webhook disponible en POST /webhook/twilio — no requiere QR');
    // Avisar al dashboard que no hay QR pendiente: el canal está listo (o falta configurar credenciales)
    try {
      await require('./whatsapp/webhook.service').notifyStatusChange({
        status: waClient.getStatus(),
        provider: 'twilio',
      });
    } catch (err) {
      logger.warn({ err: err.message }, '[Twilio] No se pudo notificar el estado al backend');
    }
    return;
  }

  // Auto-iniciar sesión al arrancar
  try {
    await waClient.connect();
  } catch (err) {
    logger.error({ err }, 'Failed to start WhatsApp connection on startup');
  }
});

// Graceful shutdown
// Al apagar el contenedor NO se cierra la sesión de WhatsApp (logout): solo se cierra el socket,
// así el bot vuelve solo después de un deploy o reinicio sin pedir QR.
async function gracefulShutdown(signal) {
  logger.info({ signal }, 'Apagando — la sesión de WhatsApp queda guardada');
  try {
    if (typeof waClient.shutdown === 'function') await waClient.shutdown();
  } catch (_) {}
  process.exit(0);
}
process.on('SIGTERM', () => gracefulShutdown('SIGTERM'));
process.on('SIGINT', () => gracefulShutdown('SIGINT'));

process.on('unhandledRejection', (reason) => {
  logger.error({ reason }, 'Unhandled Promise Rejection');
});

// Un error inesperado de Baileys no debe tumbar el proceso (Docker lo reiniciaría y se perdería el estado)
process.on('uncaughtException', (err) => {
  logger.error({ err: err?.message, stack: err?.stack }, 'Uncaught exception — el servicio sigue corriendo');
});

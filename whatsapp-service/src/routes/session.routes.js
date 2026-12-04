/**
 * Session Routes — GET /session/status, GET /session/qr, POST /session/disconnect
 */

const express = require('express');
const router = express.Router();
const waClient = require('../whatsapp/provider');

// GET /health — health check para Docker
router.get('/health', (req, res) => {
  res.json({ status: 'ok', uptime: process.uptime() });
});

// GET /session/status
router.get('/status', (req, res) => {
  res.json({
    status: waClient.getStatus(),
    timestamp: new Date().toISOString(),
  });
});

// GET /session/qr — retorna el QR en base64 si está disponible
router.get('/qr', (req, res) => {
  const info = waClient.getQRInfo
    ? waClient.getQRInfo()
    : { qr: waClient.getQR(), generatedAt: null, expiresInMs: null };
  const status = waClient.getStatus();

  if (status === 'CONNECTED') {
    return res.json({ status: 'CONNECTED', qr: null, generatedAt: null, expiresInMs: null });
  }

  if (!info.qr) {
    return res.status(202).json({
      status,
      message: 'QR not ready yet. Retry in a few seconds.',
      qr: null,
      generatedAt: null,
      expiresInMs: null,
    });
  }

  res.json({
    status,
    qr: info.qr,
    generatedAt: info.generatedAt,
    expiresInMs: info.expiresInMs,
  });
});

// POST /session/reconnect — forzar reconexión
router.post('/reconnect', async (req, res) => {
  try {
    await waClient.connect();
    res.json({ message: 'Reconnect initiated' });
  } catch (err) {
    res.status(500).json({ error: err.message });
  }
});

// POST /session/disconnect — logout manual
router.post('/disconnect', async (req, res) => {
  try {
    const result = await waClient.disconnect();
    res.json({ message: 'Disconnected successfully', ...(result?.warning ? { warning: result.warning } : {}) });
  } catch (err) {
    // Nunca devolvemos 500 aquí: si el logout falla, el estado igual queda en DISCONNECTED
    // y el dashboard debe refrescar en vez de quedarse congelado en "Conectando...".
    res.json({ message: 'Disconnected with warnings', warning: err.message, status: waClient.getStatus() });
  }
});

// POST /session/reset — borrar sesión y reconectar con QR nuevo
router.post('/reset', async (req, res) => {
  try {
    await waClient.resetSession();
    res.json({ message: 'Session reset successfully' });
  } catch (err) {
    res.status(500).json({ error: err.message });
  }
});

module.exports = router;

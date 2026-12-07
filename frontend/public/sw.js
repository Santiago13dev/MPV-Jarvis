/* ============================================================
 * Service Worker — Bendito Chicharrón Panel
 * Recibe Web Push del backend y muestra la notificación
 * aunque la app esté cerrada (Android, iOS 16.4+, escritorio).
 * No cachea la app: solo notificaciones.
 * ============================================================ */

const VERSION = 'v1';

self.addEventListener('install', () => {
  self.skipWaiting();
});

self.addEventListener('activate', (event) => {
  event.waitUntil(self.clients.claim());
});

self.addEventListener('push', (event) => {
  let data = {};
  try {
    data = event.data ? event.data.json() : {};
  } catch (e) {
    data = { body: event.data ? event.data.text() : '' };
  }

  const title = data.title || 'Nuevo mensaje';
  const url = data.url || '/conversations';
  const options = {
    body: data.body || '',
    icon: '/icons/icon-192.png',
    badge: '/icons/icon-192.png',
    tag: data.tag || 'wamvp-message',
    renotify: true,
    data: { url, conversationId: data.conversationId || null },
    vibrate: [90, 40, 90],
  };

  event.waitUntil((async () => {
    // Si el dashboard está abierto y enfocado, no hace falta molestar:
    // el WebSocket ya actualiza la pantalla en vivo.
    let clients = [];
    try {
      clients = await self.clients.matchAll({ type: 'window', includeUncontrolled: true });
    } catch (e) { /* ignore */ }

    const focused = clients.some(
      (client) => client.focused && client.visibilityState === 'visible'
    );

    if (focused) {
      clients.forEach((client) => {
        try { client.postMessage({ type: 'PUSH_RECEIVED', payload: data }); } catch (e) { /* ignore */ }
      });
      return;
    }

    await self.registration.showNotification(title, options);
  })());
});

self.addEventListener('notificationclick', (event) => {
  event.notification.close();
  const target = (event.notification.data && event.notification.data.url) || '/conversations';

  event.waitUntil((async () => {
    const absoluteUrl = new URL(target, self.location.origin).href;
    const clients = await self.clients.matchAll({ type: 'window', includeUncontrolled: true });

    for (const client of clients) {
      if ('focus' in client) {
        await client.focus();
        try { client.postMessage({ type: 'NAVIGATE', url: target }); } catch (e) { /* ignore */ }
        return;
      }
    }
    if (self.clients.openWindow) {
      await self.clients.openWindow(absoluteUrl);
    }
  })());
});

/* La app puede pedir la versión activa (diagnóstico desde el dashboard) */
self.addEventListener('message', (event) => {
  if (event.data && event.data.type === 'PING') {
    event.source && event.source.postMessage({ type: 'PONG', version: VERSION });
  }
});

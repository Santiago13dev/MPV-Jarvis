import { Injectable, OnDestroy } from '@angular/core';
import { HttpClient } from '@angular/common/http';
import { BehaviorSubject, Observable, Subscription } from 'rxjs';
import { environment } from '@env/environment';
import { WebSocketService } from './websocket.service';
import { WsMessageEvent } from '../models/models';

export interface PushActionResult {
  ok: boolean;
  message: string;
}

interface PushConfig {
  enabled: boolean;
  publicKey: string;
  subscriptions: number;
}

/**
 * Notificaciones del dashboard.
 *
 * - Web Push real (RFC 8291 / VAPID): el backend envía una notificación al
 *   dispositivo por cada mensaje entrante, aunque la app esté cerrada.
 * - En iPhone/iPad solo funciona con la web agregada a la pantalla de inicio
 *   (iOS 16.4+) y aceptando el permiso desde ahí dentro.
 * - Fallback: si el navegador no soporta push, se muestra una notificación
 *   del sistema mientras el dashboard esté abierto (WebSocket).
 */
@Injectable({ providedIn: 'root' })
export class PushNotificationService implements OnDestroy {

  private static readonly API = `${environment.apiUrl}/push`;

  readonly supported: boolean =
    typeof window !== 'undefined' &&
    'serviceWorker' in navigator &&
    'PushManager' in window &&
    'Notification' in window;

  readonly isIos: boolean =
    typeof navigator !== 'undefined' &&
    (/iPad|iPhone|iPod/.test(navigator.userAgent) ||
      (navigator.platform === 'MacIntel' && (navigator as any).maxTouchPoints > 1));

  readonly isStandalone: boolean =
    typeof window !== 'undefined' &&
    (window.matchMedia('(display-mode: standalone)').matches ||
      (navigator as any).standalone === true);

  private permissionSubject = new BehaviorSubject<NotificationPermission>(
    this.supported ? Notification.permission : 'denied'
  );
  private subscribedSubject = new BehaviorSubject<boolean>(false);
  private busySubject = new BehaviorSubject<boolean>(false);

  readonly permission$: Observable<NotificationPermission> = this.permissionSubject.asObservable();
  readonly subscribed$: Observable<boolean> = this.subscribedSubject.asObservable();
  readonly busy$: Observable<boolean> = this.busySubject.asObservable();

  private registration?: ServiceWorkerRegistration;
  private wsSub?: Subscription;
  private config?: PushConfig;

  constructor(
    private http: HttpClient,
    private ws: WebSocketService
  ) {}

  get permission(): NotificationPermission {
    return this.supported ? Notification.permission : 'denied';
  }

  get subscribed(): boolean {
    return this.subscribedSubject.value;
  }

  /** ¿Se puede pedir permiso desde aquí? (en iOS hace falta estar instalada) */
  get canAskPermission(): boolean {
    return this.supported && !(this.isIos && !this.isStandalone);
  }

  /**
   * Se llama una vez logueado. Registra el service worker, sincroniza una
   * suscripción existente con el backend y arranca el fallback en pantalla.
   */
  async init(): Promise<void> {
    if (!this.supported) return;

    try {
      await this.registerWorker();
    } catch (e) {
      console.warn('[Push] No se pudo registrar el service worker', e);
    }

    // Deja la llave VAPID lista para que el clic en "Activar" sea inmediato
    // (iOS exige que la petición de permiso ocurra dentro del gesto del usuario).
    await this.loadConfig();

    // Escucha mensajes del service worker (clic en notificación → navegar)
    navigator.serviceWorker.addEventListener('message', (event: MessageEvent) => {
      const data = event.data || {};
      if (data.type === 'NAVIGATE' && typeof data.url === 'string') {
        // Navegación directa a la conversación de la notificación
        window.location.assign(data.url);
      }
    });

    // Si ya había permiso y suscripción (p.ej. recarga), re-sincroniza al backend.
    if (Notification.permission === 'granted' && (await this.getExistingSubscription())) {
      this.subscribedSubject.next(true);
      await this.syncSubscriptionWithServer();
    }

    this.startInPageFallback();
  }

  ngOnDestroy(): void {
    this.wsSub?.unsubscribe();
  }

  /**
   * Pide permiso y suscribe el dispositivo. Debe llamarse desde un clic
   * (iOS exige gesto del usuario).
   */
  async enable(): Promise<PushActionResult> {
    if (!this.supported) {
      return { ok: false, message: 'Este navegador no soporta notificaciones push.' };
    }
    if (this.isIos && !this.isStandalone) {
      return {
        ok: false,
        message: 'En iPhone abre primero la página desde el ícono de la pantalla de inicio y activa ahí las notificaciones.'
      };
    }

    this.busySubject.next(true);
    try {
      // Importante: requestPermission debe ir primero, dentro del gesto del usuario.
      const permission = await Notification.requestPermission();
      this.permissionSubject.next(permission);
      if (permission !== 'granted') {
        return { ok: false, message: 'Permiso de notificaciones denegado. Habilítalo en los ajustes del navegador.' };
      }

      const config = this.config ?? (await this.loadConfig());
      if (!config) {
        return { ok: false, message: 'El servidor no tiene las notificaciones configuradas (VAPID).' };
      }
      const cfg: PushConfig = config;

      const registration = await this.registerWorker();
      const existing = await registration.pushManager.getSubscription();
      if (existing) {
        const currentKey = this.keyToBase64(existing.options?.applicationServerKey);
        if (currentKey === cfg.publicKey) {
          await this.sendSubscription(existing);
          this.subscribedSubject.next(true);
          await this.sendTestInBackground();
          return { ok: true, message: 'Notificaciones activadas en este dispositivo.' };
        }
        await existing.unsubscribe().catch(() => undefined);
      }

      const subscription = await registration.pushManager.subscribe({
        userVisibleOnly: true,
        applicationServerKey: this.urlBase64ToUint8Array(cfg.publicKey) as BufferSource
      });

      await this.sendSubscription(subscription);
      this.subscribedSubject.next(true);
      await this.sendTestInBackground();
      return { ok: true, message: 'Notificaciones activadas. Debería llegarte una de prueba.' };
    } catch (e: any) {
      console.error('[Push] Error activando notificaciones', e);
      return { ok: false, message: e?.message || 'No se pudieron activar las notificaciones.' };
    } finally {
      this.busySubject.next(false);
    }
  }

  async disable(): Promise<PushActionResult> {
    if (!this.supported) {
      return { ok: false, message: 'Este navegador no soporta notificaciones push.' };
    }
    this.busySubject.next(true);
    try {
      const subscription = await this.getExistingSubscription();
      if (subscription) {
        await this.http.post(`${PushNotificationService.API}/unsubscribe`, {
          endpoint: subscription.endpoint
        }).toPromise().catch(() => undefined);
        await subscription.unsubscribe().catch(() => undefined);
      }
      this.subscribedSubject.next(false);
      return { ok: true, message: 'Notificaciones desactivadas en este dispositivo.' };
    } finally {
      this.busySubject.next(false);
    }
  }

  /** Envía una notificación de prueba a todos los dispositivos suscritos. */
  async sendTest(): Promise<PushActionResult> {
    try {
      const res: any = await this.http.post(`${PushNotificationService.API}/test`, {}).toPromise();
      if (res?.success === false) {
        return { ok: false, message: res?.message || 'No se pudo enviar la prueba.' };
      }
      const devices = res?.data?.devices ?? 0;
      return {
        ok: devices > 0,
        message: devices > 0
          ? `Notificación de prueba enviada a ${devices} dispositivo(s).`
          : 'Aún no hay dispositivos suscritos.'
      };
    } catch (e: any) {
      return { ok: false, message: e?.error?.message || 'No se pudo enviar la prueba.' };
    }
  }

  // ── Internos ─────────────────────────────────────────────────────────────

  private async registerWorker(): Promise<ServiceWorkerRegistration> {
    if (this.registration) return this.registration;
    this.registration = await navigator.serviceWorker.register('/sw.js', { scope: '/' });
    await navigator.serviceWorker.ready;
    return this.registration;
  }

  private async loadConfig(): Promise<PushConfig | null> {
    try {
      const res: any = await this.http.get(`${PushNotificationService.API}/config`).toPromise();
      const cfg: PushConfig = res?.data;
      if (cfg?.enabled && cfg.publicKey) {
        this.config = cfg;
        return cfg;
      }
    } catch {
      /* sin conexión o sin JWT todavía: se reintenta al activar */
    }
    return null;
  }

  private async getExistingSubscription(): Promise<PushSubscription | null> {
    try {
      const registration = await navigator.serviceWorker.getRegistration('/');
      if (!registration) return null;
      return await registration.pushManager.getSubscription();
    } catch {
      return null;
    }
  }

  private async sendSubscription(subscription: PushSubscription): Promise<void> {
    const json: any = subscription.toJSON();
    await this.http.post(`${PushNotificationService.API}/subscriptions`, {
      endpoint: subscription.endpoint,
      keys: {
        p256dh: json?.keys?.p256dh,
        auth: json?.keys?.auth
      },
      userAgent: navigator.userAgent
    }).toPromise();
  }

  private async syncSubscriptionWithServer(): Promise<void> {
    const sub = await this.getExistingSubscription();
    if (sub) await this.sendSubscription(sub).catch(() => undefined);
  }

  private async sendTestInBackground(): Promise<void> {
    this.http.post(`${PushNotificationService.API}/test`, {}).toPromise().catch(() => undefined);
  }

  /**
   * Fallback: si el navegador no tiene push activo (o no lo soporta),
   * muestra notificaciones del sistema mientras el dashboard está abierto.
   */
  private startInPageFallback(): void {
    if (!this.supported) return;
    if (this.wsSub) return;

    this.wsSub = this.ws.onNewMessage().subscribe((ev: WsMessageEvent) => {
      if (this.subscribedSubject.value) return;
      if (Notification.permission !== 'granted') return;
      if (!document.hidden) return;
      if (ev.direction !== 'INBOUND') return;
      if (this.isIos) return; // iOS solo permite notificaciones desde la app instalada

      try {
        const name = ev.displayName || ev.phone;
        new Notification(name, {
          body: ev.content || 'Nuevo mensaje',
          icon: '/icons/icon-192.png',
          tag: 'conv-' + ev.conversationId
        } as NotificationOptions);
      } catch {
        /* Safari puede no permitir Notification desde la página */
      }
    });
  }

  private urlBase64ToUint8Array(base64String: string): Uint8Array {
    const padding = '='.repeat((4 - (base64String.length % 4)) % 4);
    const base64 = (base64String + padding).replace(/-/g, '+').replace(/_/g, '/');
    const rawData = window.atob(base64);
    const output = new Uint8Array(rawData.length);
    for (let i = 0; i < rawData.length; ++i) {
      output[i] = rawData.charCodeAt(i);
    }
    return output;
  }

  private keyToBase64(key?: ArrayBuffer | null): string {
    if (!key) return '';
    const bytes = new Uint8Array(key);
    let binary = '';
    bytes.forEach(b => (binary += String.fromCharCode(b)));
    return window.btoa(binary).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
  }
}

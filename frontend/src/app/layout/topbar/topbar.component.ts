import { Component, HostListener, OnInit, OnDestroy } from '@angular/core';
import { Router, NavigationEnd } from '@angular/router';
import { Subscription, filter } from 'rxjs';
import { ApiService } from '../../core/services/api.service';
import { WebSocketService } from '../../core/services/websocket.service';
import { PushNotificationService } from '../../core/services/push-notification.service';
import { SessionStatus } from '../../core/models/models';

@Component({
  selector: 'app-topbar',
  template: `
    <header class="topbar">
      <div class="topbar-left">
        <!-- Volver: en las pantallas de Ajustes y dentro de un chat -->
        <button class="back" type="button" *ngIf="backTo" (click)="goBack()" aria-label="Volver">
          <app-icon name="back" [size]="22"></app-icon>
          <span>{{ backLabel }}</span>
        </button>
        <!-- En el celular, la pantalla de inicio muestra el logo como una app -->
        <img *ngIf="isHome" class="top-logo" src="brand/logo-small.png" alt="El Bendito Chicharrón" width="480" height="245">
        <h2 class="page-title" [class.hide-mobile]="isHome">{{ pageTitle }}</h2>
      </div>
      <div class="topbar-right">
        <!-- Campana de notificaciones -->
        <div class="notif-wrap">
          <button class="notif-btn" type="button"
                  [class.on]="pushOn"
                  (click)="toggleNotifPanel($event)"
                  [attr.aria-label]="pushOn ? 'Notificaciones activas' : 'Activar notificaciones'">
            <svg viewBox="0 0 24 24" width="20" height="20" fill="none"
                 stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"
                 aria-hidden="true">
              <path d="M18 8a6 6 0 0 0-12 0c0 7-3 9-3 9h18s-3-2-3-9"></path>
              <path d="M13.7 21a2 2 0 0 1-3.4 0"></path>
            </svg>
            <span class="notif-dot" *ngIf="pushOn"></span>
          </button>

          <div class="notif-panel" *ngIf="notifPanelOpen" (click)="$event.stopPropagation()">
            <h4>Notificaciones</h4>

            <ng-container *ngIf="push.supported; else notSupportedTpl">
              <ng-container *ngIf="push.canAskPermission; else iosHintTpl">
                <p class="notif-text" *ngIf="!pushOn">
                  Recibe un aviso en este dispositivo cuando llegue un mensaje nuevo,
                  aunque la app esté cerrada.
                </p>
                <p class="notif-text ok" *ngIf="pushOn">
                  ✅ Activadas en este dispositivo. Te avisaremos de cada chat nuevo.
                </p>

                <button class="notif-action" type="button"
                        *ngIf="!pushOn"
                        [disabled]="notifBusy"
                        (click)="activarNotificaciones()">
                  {{ notifBusy ? 'Activando…' : 'Activar notificaciones' }}
                </button>

                <div class="notif-row" *ngIf="pushOn">
                  <button class="notif-action ghost" type="button"
                          [disabled]="notifBusy"
                          (click)="enviarPrueba()">Enviar prueba</button>
                  <button class="notif-link" type="button"
                          [disabled]="notifBusy"
                          (click)="desactivarNotificaciones()">Desactivar</button>
                </div>
              </ng-container>

              <ng-template #iosHintTpl>
                <p class="notif-text">
                  📱 En iPhone/iPad primero abre esta página desde el ícono de la
                  pantalla de inicio (Compartir → “Agregar a inicio”) y activa las
                  notificaciones desde ahí.
                </p>
              </ng-template>
            </ng-container>

            <ng-template #notSupportedTpl>
              <p class="notif-text">
                Este navegador no soporta notificaciones push. Prueba con Chrome,
                Edge o Safari actualizado.
              </p>
            </ng-template>

            <p class="notif-msg" *ngIf="notifMessage">{{ notifMessage }}</p>
            <p class="notif-hint" *ngIf="pushOn">
              Si no llegan, revisa que las notificaciones de este sitio estén
              permitidas en los ajustes del teléfono.
            </p>
          </div>
        </div>

        <!-- Estado sesión WhatsApp -->
        <a class="session-pill" routerLink="/whatsapp" [class]="'session-pill pill-' + sessionStatus.toLowerCase()" title="Conexión de WhatsApp">
          <span class="status-dot"
            [class.connected]="sessionStatus === 'CONNECTED'"
            [class.connecting]="sessionStatus === 'CONNECTING' || sessionStatus === 'QR_READY'"
            [class.disconnected]="sessionStatus === 'DISCONNECTED' || sessionStatus === 'ERROR'">
          </span>
          <span class="long">{{ sessionLabel }}</span>
          <span class="short">{{ sessionStatus === 'CONNECTED' ? 'Conectado' : sessionStatus === 'QR_READY' || sessionStatus === 'CONNECTING' ? 'Conectando' : 'Apagado' }}</span>
        </a>
      </div>
    </header>
  `,
  styles: [`
    .topbar {
      height: var(--topbar-height);
      padding-top: var(--safe-top);
      background: rgba(255, 255, 255, 0.92);
      backdrop-filter: blur(12px);
      border-bottom: 1px solid var(--color-border);
      display: flex;
      align-items: center;
      justify-content: space-between;
      gap: var(--spacing-sm);
      padding-left: var(--content-padding);
      padding-right: var(--content-padding);
      flex-shrink: 0;
    }
    .topbar-left { min-width: 0; flex: 1; display: flex; align-items: center; gap: 10px; }
    .back {
      display: inline-flex; align-items: center; gap: 2px; padding: 6px 10px 6px 4px; border-radius: 12px;
      border: 1px solid var(--color-border); background: var(--color-bg-card); color: var(--color-primary-dark);
      font-family: inherit; font-size: 14px; font-weight: 600; cursor: pointer; flex-shrink: 0;
    }
    .page-title {
      font-family: var(--font-display);
      font-size: 20px;
      font-weight: 700;
      color: var(--color-text-primary);
      white-space: nowrap;
      overflow: hidden;
      text-overflow: ellipsis;
    }
    .topbar-right { display: flex; align-items: center; gap: var(--spacing-md); flex-shrink: 0; }
    .top-logo { display: none; height: 42px; width: auto; }
    @media (max-width: 767px) {
      .top-logo { display: block; }
      .page-title.hide-mobile { display: none; }
    }

    .session-pill {
      display: flex;
      align-items: center;
      gap: var(--spacing-sm);
      padding: 6px 14px;
      border-radius: var(--radius-full);
      font-size: var(--font-size-sm);
      font-weight: 500;
      border: 1px solid var(--color-border);
      background: var(--color-bg-input);
      white-space: nowrap;
    }

    .session-pill { text-decoration: none !important; }
    .session-pill .short { display: none; }
    @media (max-width: 767px) {
      .session-pill .long { display: none; }
      .session-pill .short { display: inline; }
      .page-title { font-size: 18px; }
      .back span { display: none; }
    }

    /* En pantallas muy angostas solo se muestra el punto de estado */
    @media (max-width: 380px) {
      .session-pill { padding: 6px; gap: 0; }
      .session-pill .short { display: none; }
    }
    .pill-connected  { border-color: rgba(43,174,74,0.4); background: rgba(43,174,74,0.08); color: var(--color-success); }
    .pill-qr_ready   { border-color: rgba(245,158,11,0.4); background: rgba(245,158,11,0.08); color: var(--color-warning); }
    .pill-connecting { border-color: rgba(59,130,246,0.4); background: rgba(59,130,246,0.08); color: var(--color-info); }
    .pill-disconnected, .pill-error {
      border-color: rgba(239,68,68,0.4); background: rgba(239,68,68,0.08); color: var(--color-error);
    }

    /* ── Notificaciones ─────────────────────────────────────── */
    .notif-wrap { position: relative; }

    .notif-btn {
      position: relative;
      display: inline-flex;
      align-items: center;
      justify-content: center;
      width: 38px;
      height: 38px;
      border-radius: var(--radius-full);
      border: 1px solid var(--color-border);
      background: var(--color-bg-input);
      color: var(--color-text-secondary);
      cursor: pointer;
      transition: background 0.15s ease, color 0.15s ease, border-color 0.15s ease;
    }
    .notif-btn:hover { background: var(--color-bg-hover, rgba(0,0,0,0.04)); }
    .notif-btn.on {
      color: #1E88E5;
      border-color: rgba(30,136,229,0.45);
      background: rgba(30,136,229,0.10);
    }
    .notif-dot {
      position: absolute;
      top: 6px;
      right: 7px;
      width: 7px;
      height: 7px;
      border-radius: 50%;
      background: #22C55E;
      box-shadow: 0 0 0 2px var(--color-bg-surface);
    }

    .notif-panel {
      position: absolute;
      top: calc(100% + 10px);
      right: 0;
      width: 290px;
      max-width: calc(100vw - 32px);
      background: var(--color-bg-surface);
      border: 1px solid var(--color-border);
      border-radius: var(--radius-lg, 14px);
      box-shadow: 0 18px 40px rgba(0,0,0,0.18);
      padding: 16px;
      z-index: 60;
    }
    .notif-panel h4 {
      margin: 0 0 8px;
      font-size: var(--font-size-md);
      font-weight: 700;
      color: var(--color-text-primary);
    }
    .notif-text {
      margin: 0 0 12px;
      font-size: var(--font-size-sm);
      line-height: 1.45;
      color: var(--color-text-secondary);
    }
    .notif-text.ok { color: var(--color-success, #16A34A); }
    .notif-action {
      width: 100%;
      padding: 10px 14px;
      border: none;
      border-radius: var(--radius-md, 10px);
      background: #1E88E5;
      color: #fff;
      font-size: var(--font-size-sm);
      font-weight: 600;
      cursor: pointer;
    }
    .notif-action:disabled { opacity: 0.6; cursor: default; }
    .notif-action.ghost {
      background: transparent;
      color: var(--color-text-primary);
      border: 1px solid var(--color-border);
      flex: 1;
    }
    .notif-row { display: flex; align-items: center; gap: 10px; }
    .notif-link {
      background: none;
      border: none;
      padding: 0;
      font-size: var(--font-size-sm);
      color: var(--color-error, #DC2626);
      cursor: pointer;
      text-decoration: underline;
      white-space: nowrap;
    }
    .notif-msg {
      margin: 10px 0 0;
      font-size: var(--font-size-xs, 12px);
      color: var(--color-text-primary);
      background: rgba(0,0,0,0.04);
      border-radius: 8px;
      padding: 8px 10px;
    }
    .notif-hint {
      margin: 8px 0 0;
      font-size: var(--font-size-xs, 12px);
      color: var(--color-text-muted, #94A3B8);
    }

    @media (max-width: 380px) {
      .notif-btn { width: 34px; height: 34px; }
    }
  `]
})
export class TopbarComponent implements OnInit, OnDestroy {
  sessionStatus: SessionStatus = 'DISCONNECTED';
  pageTitle = 'Hoy';
  isHome = false;

  notifPanelOpen = false;
  notifBusy = false;
  notifMessage = '';
  pushOn = false;

  private subs = new Subscription();

  private routeTitles: Record<string, string> = {
    '/dashboard':     'Hoy',
    '/metricas':      'Cómo va el bot',
    '/whatsapp':      'Conexión de WhatsApp',
    '/conversations': 'Chats',
    '/reservations':  'Reservas',
    '/faqs':          'Respuestas del bot',
    '/config':        'Datos del restaurante',
    '/ajustes':       'Ajustes',
  };

  /** A dónde lleva el botón "Volver" (null = no se muestra). */
  backTo: string | null = null;
  backLabel = '';

  private parentOf(url: string): { to: string; label: string } | null {
    const path = url.split('?')[0];
    if (['/whatsapp', '/faqs', '/config', '/metricas'].includes(path)) return { to: '/ajustes', label: 'Ajustes' };
    if (path.startsWith('/conversations/')) return { to: '/conversations', label: 'Chats' };
    return null;
  }

  private applyRoute(url: string): void {
    const base = '/' + url.split('?')[0].split('/')[1];
    this.pageTitle = this.routeTitles[base] || 'Bendito Chicharrón';
    this.isHome = base === '/dashboard' || base === '/';
    const parent = this.parentOf(url);
    this.backTo = parent?.to ?? null;
    this.backLabel = parent?.label ?? '';
  }

  goBack(): void {
    if (this.backTo) this.router.navigateByUrl(this.backTo);
  }

  get sessionLabel(): string {
    const labels: Record<SessionStatus, string> = {
      CONNECTED:    'WhatsApp conectado',
      CONNECTING:   'Conectando...',
      QR_READY:     'Escanear QR',
      DISCONNECTED: 'Desconectado',
      ERROR:        'Error de conexión',
    };
    return labels[this.sessionStatus] || this.sessionStatus;
  }

  constructor(
    private apiService: ApiService,
    private wsService: WebSocketService,
    private router: Router,
    public push: PushNotificationService
  ) {}

  ngOnInit(): void {
    // Título dinámico según la ruta (también al abrir una página directamente)
    this.applyRoute(this.router.url);
    this.subs.add(
      this.router.events
        .pipe(filter(e => e instanceof NavigationEnd))
        .subscribe((e) => {
          this.applyRoute((e as NavigationEnd).urlAfterRedirects);
        })
    );

    // Cargar estado inicial
    this.apiService.getSessionStatus().subscribe(r => {
      if (r?.data?.status) this.sessionStatus = r.data.status as SessionStatus;
    });

    // Actualizar en tiempo real vía WebSocket
    this.subs.add(
      this.wsService.onSessionStatus().subscribe(e => {
        this.sessionStatus = e.status;
      })
    );

    // Estado de las notificaciones push
    this.subs.add(this.push.subscribed$.subscribe(on => (this.pushOn = on)));
    this.subs.add(this.push.busy$.subscribe(busy => (this.notifBusy = busy)));
  }

  ngOnDestroy(): void {
    this.subs.unsubscribe();
  }

  // ── Notificaciones ───────────────────────────────────────────────────────

  toggleNotifPanel(event: Event): void {
    event.stopPropagation();
    this.notifPanelOpen = !this.notifPanelOpen;
    this.notifMessage = '';
  }

  @HostListener('document:click')
  closeNotifPanel(): void {
    this.notifPanelOpen = false;
  }

  async activarNotificaciones(): Promise<void> {
    this.notifMessage = '';
    const result = await this.push.enable();
    this.notifMessage = result.message;
    this.pushOn = this.push.subscribed;
  }

  async desactivarNotificaciones(): Promise<void> {
    this.notifMessage = '';
    const result = await this.push.disable();
    this.notifMessage = result.message;
    this.pushOn = this.push.subscribed;
  }

  async enviarPrueba(): Promise<void> {
    this.notifMessage = '';
    const result = await this.push.sendTest();
    this.notifMessage = result.message;
  }
}

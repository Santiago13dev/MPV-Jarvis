import { Component, OnInit, OnDestroy } from '@angular/core';
import { Subscription, EMPTY, of } from 'rxjs';
import { catchError } from 'rxjs/operators';
import { ApiService } from '../../core/services/api.service';
import { WebSocketService } from '../../core/services/websocket.service';
import { SessionStatus } from '../../core/models/models';

@Component({
  selector: 'app-whatsapp-status',
  template: `
    <div class="ui-page wa">
      <header class="ui-head">
        <div class="ui-head-text">
          <h1>Conexión de WhatsApp</h1>
          <p>El bot usa el WhatsApp del restaurante. Si está conectado, no tienes que hacer nada aquí.</p>
        </div>
      </header>

      <!-- Estado -->
      <section class="state card" [ngClass]="'st-' + tone">
        <span class="state-icon"><app-icon [name]="tone === 'ok' ? 'check' : tone === 'wait' ? 'clock' : 'alert'" [size]="34" [stroke]="2.4"></app-icon></span>
        <div class="state-text">
          <h2>{{ title }}</h2>
          <p>{{ subtitle }}</p>
          <p class="meta" *ngIf="status === 'CONNECTED' && phone">Número del bot: <b>{{ prettyPhone(phone) }}</b></p>
          <p class="meta" *ngIf="status === 'CONNECTED' && connectedAt">Conectado desde el {{ connectedAt | date:"d 'de' MMMM, h:mm a" }}</p>
          <p class="meta err" *ngIf="errorMessage && status !== 'CONNECTED'">Detalle: {{ errorMessage }}</p>
        </div>
        <div class="state-actions">
          <button class="ui-btn" *ngIf="status === 'DISCONNECTED' || status === 'ERROR'" (click)="reconnect()">
            <app-icon name="whatsapp" [size]="20"></app-icon> Conectar
          </button>
          <button class="ui-btn line" (click)="refreshStatus()"><app-icon name="refresh" [size]="18"></app-icon> Revisar de nuevo</button>
        </div>
      </section>

      <!-- Código QR -->
      <section class="qr-wrap" *ngIf="status === 'QR_READY' || status === 'CONNECTING'">
        <div class="card qr-card">
          <h3>Escanea este código</h3>
          <div class="qr-box" *ngIf="qrCode; else waitingQr">
            <img [src]="qrCode" alt="Código QR de WhatsApp">
            <div class="qr-bar" *ngIf="qrSecondsLeft > 0"><div [style.width.%]="qrProgress"></div></div>
            <p class="muted">{{ qrSecondsLeft > 0 ? 'Cambia en ' + qrSecondsLeft + ' segundos (es normal)' : 'Generando un código nuevo…' }}</p>
          </div>
          <ng-template #waitingQr>
            <div class="qr-box empty"><div class="spinner"></div><p class="muted">Preparando el código…</p></div>
          </ng-template>
        </div>

        <div class="card steps-card">
          <h3>Cómo escanearlo</h3>
          <ol class="steps">
            <li><span>1</span><div>Toma el <b>celular del restaurante</b> (el número del bot) y abre WhatsApp.</div></li>
            <li><span>2</span><div>Toca los tres puntos <b>⋮</b> (en iPhone: <b>Configuración</b>) y luego <b>Dispositivos vinculados</b>.</div></li>
            <li><span>3</span><div>Toca <b>Vincular un dispositivo</b> y apunta la cámara a este código.</div></li>
            <li><span>4</span><div>Espera unos segundos: arriba dirá <b>"El bot está funcionando"</b>.</div></li>
          </ol>
          <p class="tip">¿El código no carga o sale error? Toca <b>"Generar código nuevo"</b>.</p>
          <button class="ui-btn soft" (click)="sheet = 'reset'">Generar código nuevo</button>
        </div>
      </section>

      <section class="card tips" *ngIf="status === 'CONNECTED'">
        <h3>Para que no se desconecte</h3>
        <ul>
          <li>Deja el celular del restaurante con batería e internet.</li>
          <li>No cierres la sesión de WhatsApp en ese celular ni quites "Dispositivos vinculados".</li>
          <li>Si se desconecta, te llega un aviso y en "Hoy" sale un recuadro rojo.</li>
        </ul>
      </section>

      <div class="danger-zone">
        <button *ngIf="status === 'CONNECTED'" class="danger-link" (click)="sheet = 'disconnect'">Desconectar WhatsApp</button>
        <button *ngIf="status === 'DISCONNECTED' || status === 'ERROR'" class="danger-link" (click)="sheet = 'reset'">Empezar de cero con un código nuevo</button>
      </div>
    </div>

    <div class="ui-sheet-bg" *ngIf="sheet" (click)="sheet = null">
      <div class="ui-sheet" (click)="$event.stopPropagation()">
        <span class="ui-sheet-handle"></span>
        <ng-container *ngIf="sheet === 'disconnect'">
          <h3>¿Desconectar WhatsApp?</h3>
          <p class="ui-sheet-sub">El bot dejará de responder a los clientes. Para volver a encenderlo tendrás que escanear el código con el celular del restaurante.</p>
          <div class="ui-sheet-actions">
            <button class="ui-btn soft" (click)="sheet = null">No, dejarlo</button>
            <button class="ui-btn red" (click)="disconnect()">Sí, desconectar</button>
          </div>
        </ng-container>
        <ng-container *ngIf="sheet === 'reset'">
          <h3>¿Generar un código nuevo?</h3>
          <p class="ui-sheet-sub">Se borra la conexión anterior y aparece un código nuevo para escanear con el celular del restaurante.</p>
          <div class="ui-sheet-actions">
            <button class="ui-btn soft" (click)="sheet = null">Cancelar</button>
            <button class="ui-btn" (click)="resetSession()">Sí, código nuevo</button>
          </div>
        </ng-container>
      </div>
    </div>
  `,
  styles: [`
    .wa { max-width: 980px; }
    .muted { color: var(--color-text-secondary); font-size: 14px; }
    .state { display: flex; align-items: center; gap: 18px; flex-wrap: wrap; margin-bottom: 14px;
      &.st-ok { background: linear-gradient(135deg, #EAF4EC, #fff 60%); border-color: #CFE3D3; }
      &.st-bad { background: linear-gradient(135deg, #FDE4E2, #fff 60%); border-color: #F1C4BD; }
      &.st-wait { background: linear-gradient(135deg, var(--color-accent-light), #fff 60%); border-color: #FFD9A8; } }
    .state-icon { width: 72px; height: 72px; border-radius: 50%; display: grid; place-items: center; flex-shrink: 0; color: #fff;
      background: var(--color-forest); box-shadow: 0 10px 24px rgba(43,174,74,.25); }
    .st-bad .state-icon { background: var(--color-error); box-shadow: 0 10px 24px rgba(224,48,42,.25); }
    .st-wait .state-icon { background: var(--color-accent); box-shadow: 0 10px 24px rgba(247,148,29,.3); }
    .state-text { flex: 1; min-width: 220px;
      h2 { font-family: var(--font-display); font-size: 24px; color: var(--color-brown); }
      p { color: var(--color-text-secondary); margin-top: 4px; line-height: 1.45; }
      .meta { font-size: 14px; } .err { color: var(--color-error); } }
    .state-actions { display: flex; gap: 10px; flex-wrap: wrap; }
    @media (max-width: 600px) { .state { flex-direction: column; align-items: flex-start; } .state-actions, .state-actions .ui-btn { width: 100%; } }

    .qr-wrap { display: grid; grid-template-columns: minmax(0, 1fr) minmax(0, 1fr); gap: 14px; margin-bottom: 14px; }
    @media (max-width: 860px) { .qr-wrap { grid-template-columns: 1fr; } }
    .qr-card { text-align: center; }
    .qr-box { display: flex; flex-direction: column; align-items: center; gap: 10px; margin-top: 8px;
      img { width: 100%; max-width: 300px; border-radius: 16px; background: #fff; padding: 10px; border: 1px solid var(--color-border); }
      &.empty { min-height: 260px; justify-content: center; } }
    .qr-bar { width: 100%; max-width: 300px; height: 6px; border-radius: 3px; background: var(--color-bg-input); overflow: hidden;
      div { height: 100%; background: var(--color-forest); transition: width 1s linear; } }
    .steps-card { display: flex; flex-direction: column; gap: 12px; }
    .steps { list-style: none; display: flex; flex-direction: column; gap: 12px;
      li { display: flex; gap: 12px; align-items: flex-start; font-size: 15px; line-height: 1.45; }
      span { width: 30px; height: 30px; border-radius: 50%; flex-shrink: 0; display: grid; place-items: center;
        background: var(--color-primary-light); color: var(--color-primary-dark); font-weight: 700; } }
    .tip { font-size: 14px; color: var(--color-text-secondary); }
    .tips { margin-bottom: 14px; ul { padding-left: 20px; display: flex; flex-direction: column; gap: 6px; color: var(--color-text-secondary); line-height: 1.45; } }
    .danger-zone { text-align: center; margin: 10px 0 24px; }
    .danger-link { border: none; background: none; color: var(--color-error); font-family: inherit; font-size: 15px; font-weight: 600; cursor: pointer; padding: 10px; }
  `]
})
export class WhatsappStatusComponent implements OnInit, OnDestroy {
  status: SessionStatus = 'DISCONNECTED';
  phone = '';
  qrCode: string | null = null;
  connectedAt: string | null = null;
  errorMessage: string | null = null;
  qrExpiresAt = 0;
  now = Date.now();
  sheet: 'disconnect' | 'reset' | null = null;

  private subs = new Subscription();
  private qrPollingInterval: any;
  private ticker: any;

  get qrSecondsLeft(): number {
    if (!this.qrExpiresAt) return 0;
    return Math.max(0, Math.round((this.qrExpiresAt - this.now) / 1000));
  }

  /** % de vida restante del QR (60 s), para la barra */
  get qrProgress(): number {
    return Math.min(100, Math.max(0, (this.qrSecondsLeft / 60) * 100));
  }

  private applyQr(data: { qr?: string | null; expiresInMs?: number | null; status?: string } | null | undefined): void {
    if (!data) return;
    if (data.qr) {
      const changed = data.qr !== this.qrCode;
      this.qrCode = data.qr;
      // Solo reinicia el contador cuando llega un QR distinto
      if (changed || !this.qrExpiresAt) {
        this.qrExpiresAt = Date.now() + (data.expiresInMs ?? 60_000);
      }
    }
    if (data.status && data.status !== 'ERROR') {
      this.status = data.status as SessionStatus;
    }
  }

  get tone(): 'ok' | 'bad' | 'wait' {
    return this.status === 'CONNECTED' ? 'ok' : this.status === 'QR_READY' || this.status === 'CONNECTING' ? 'wait' : 'bad';
  }

  get title(): string {
    switch (this.status) {
      case 'CONNECTED': return 'El bot está funcionando';
      case 'QR_READY': return 'Falta escanear el código';
      case 'CONNECTING': return 'Conectando…';
      case 'ERROR': return 'Hubo un problema con WhatsApp';
      default: return 'El bot está apagado';
    }
  }

  get subtitle(): string {
    switch (this.status) {
      case 'CONNECTED': return 'WhatsApp está conectado y el bot responde a los clientes.';
      case 'QR_READY': return 'Escanea el código de abajo con el celular del restaurante.';
      case 'CONNECTING': return 'Espera unos segundos…';
      case 'ERROR': return 'Toca "Conectar". Si no funciona, genera un código nuevo.';
      default: return 'Los clientes no están recibiendo respuesta. Toca "Conectar".';
    }
  }

  prettyPhone(p: string): string {
    const d = (p || '').replace(/\D/g, '');
    const local = d.length === 12 && d.startsWith('57') ? d.substring(2) : d;
    return local.length === 10 ? `${local.slice(0, 3)} ${local.slice(3, 6)} ${local.slice(6)}` : p;
  }

  constructor(private api: ApiService, private ws: WebSocketService) {}

  ngOnInit(): void {
    this.refreshStatus();

    // Actualización en tiempo real via WebSocket
    this.subs.add(
      this.ws.onSessionStatus().pipe(
        catchError(() => EMPTY)
      ).subscribe(e => {
        this.status = e.status;
        if (e.phoneNumber) this.phone = e.phoneNumber;
        if (e.qrCode) this.qrCode = e.qrCode;
      })
    );

    // Polling del QR cada 5 s mientras espera escaneo (el QR vive 60 s)
    this.qrPollingInterval = setInterval(() => {
      if (this.status === 'QR_READY' || this.status === 'CONNECTING') {
        this.api.getQrCode().pipe(
          catchError(() => EMPTY)
        ).subscribe(r => this.applyQr(r?.data));
      }
    }, 5000);

    // Contador de vencimiento del QR
    this.ticker = setInterval(() => { this.now = Date.now(); }, 1000);
  }

  refreshStatus(): void {
    this.api.getSessionStatus().pipe(
      catchError(() => EMPTY)
    ).subscribe(r => {
      if (r?.data) {
        this.status       = r.data.status;
        this.phone        = r.data.phoneNumber || '';
        this.qrCode       = r.data.qrCode || null;
        this.connectedAt  = r.data.connectedAt || null;
        this.errorMessage = r.data.errorMessage || null;
      }
    });
    this.api.getQrCode().pipe(
      catchError(() => EMPTY)
    ).subscribe(r => this.applyQr(r?.data));
  }

  reconnect(): void {
    this.status = 'CONNECTING';
    this.api.reconnectWhatsapp().pipe(
      catchError(() => EMPTY)
    ).subscribe(() => this.refreshStatus());
  }

  disconnect(): void {
    this.sheet = null;
    // Aunque el servicio responda error (p. ej. el socket ya estaba cerrado), refrescamos el
    // estado real para que la pantalla no se quede congelada en "Conectando...".
    this.api.disconnectWhatsapp().pipe(
      catchError(() => of(null))
    ).subscribe(() => {
      this.status = 'DISCONNECTED';
      this.qrCode = null;
      this.refreshStatus();
    });
  }

  resetSession(): void {
    this.sheet = null;
    this.status = 'CONNECTING';
    this.qrCode = null;
    this.phone = '';
    this.connectedAt = null;
    this.errorMessage = null;
    this.api.resetWhatsapp().pipe(
      catchError(() => EMPTY)
    ).subscribe(() => this.refreshStatus());
  }

  ngOnDestroy(): void {
    this.subs.unsubscribe();
    clearInterval(this.qrPollingInterval);
    clearInterval(this.ticker);
  }
}

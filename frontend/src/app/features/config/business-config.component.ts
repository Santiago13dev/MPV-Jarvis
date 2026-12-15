import { Component, OnInit } from '@angular/core';
import { ApiService } from '../../core/services/api.service';
import { BusinessConfig } from '../../core/models/models';

/**
 * "Datos del restaurante": solo lo que de verdad cambia el comportamiento del bot, explicado en palabras sencillas.
 * (El horario laboral y el mensaje "fuera de horario" ya no se usan: el bot atiende 24/7.)
 */
@Component({
  selector: 'app-business-config',
  template: `
    <div class="ui-page cfg">
      <header class="ui-head">
        <div class="ui-head-text">
          <h1>Datos del restaurante</h1>
          <p>Lo que el bot necesita saber. Cambia algo, toca "Guardar" y el bot lo usa de inmediato.</p>
        </div>
      </header>

      <div class="loading" *ngIf="!config && !error"><div class="spinner"></div></div>
      <div class="ui-empty" *ngIf="error"><strong>No pude cargar los datos</strong><p>Revisa el internet e intenta de nuevo.</p></div>

      <ng-container *ngIf="config as c">
        <section class="card">
          <div class="sec-head"><span class="sec-icon"><app-icon name="whatsapp" [size]="22"></app-icon></span>
            <div><h3>WhatsApp del dueño</h3><p>El celular desde el que atiendes a los clientes.</p></div></div>
          <label class="ui-field">Número de celular
            <input type="tel" inputmode="numeric" [(ngModel)]="c.adminPhone" placeholder="314 261 7362">
          </label>
          <ul class="facts">
            <li>Te llegan los clientes que piden hablar con una persona, las reservas nuevas y los comprobantes de pago.</li>
            <li>Lo que respondas desde ese WhatsApp le llega al cliente desde el número del restaurante.</li>
            <li>Escribe <b>#ayuda</b> desde ese celular para ver todo lo que puedes hacer.</li>
          </ul>
          <p class="warn"><app-icon name="alert" [size]="16"></app-icon> No pongas aquí el número del bot.</p>
        </section>

        <section class="card">
          <div class="sec-head"><span class="sec-icon"><app-icon name="chat" [size]="22"></app-icon></span>
            <div><h3>Saludo del bot</h3><p>Lo primero que recibe un cliente cuando escribe.</p></div></div>
          <label class="ui-field"><textarea rows="5" [(ngModel)]="c.welcomeMessage"
            placeholder="¡Hola! 👋 Bienvenido a La Montaña del Bendito Chicharrón. ¿En qué te puedo ayudar?"></textarea></label>
          <div class="preview" *ngIf="c.welcomeMessage">
            <span class="preview-label">Así lo ve el cliente</span>
            <div class="bubble">{{ c.welcomeMessage }}</div>
          </div>
        </section>

        <section class="card">
          <div class="sec-head"><span class="sec-icon"><app-icon name="star" [size]="22"></app-icon></span>
            <div><h3>Reseñas en Google</h3><p>Al día siguiente de la visita, el bot pregunta cómo les fue. A quien pone 4 o 5 estrellas le manda este enlace.</p></div></div>
          <label class="ui-field">Enlace para dejar reseña
            <input type="url" [(ngModel)]="c.googleReviewUrl" placeholder="https://g.page/r/…/review">
          </label>
          <details class="how">
            <summary>¿Dónde consigo el enlace?</summary>
            <ol>
              <li>En Google busca el nombre del restaurante con la cuenta del negocio abierta.</li>
              <li>Toca <b>"Pedir reseñas"</b> (o "Obtener más reseñas").</li>
              <li>Copia el enlace y pégalo aquí.</li>
            </ol>
          </details>
        </section>

        <section class="card">
          <div class="sec-head"><span class="sec-icon"><app-icon name="home" [size]="22"></app-icon></span>
            <div><h3>Nombre del restaurante</h3></div></div>
          <label class="ui-field"><input [(ngModel)]="c.businessName" placeholder="La Montaña del Bendito Chicharrón"></label>
        </section>

        <section class="card">
          <button class="adv-toggle" (click)="advanced = !advanced">
            <span><app-icon name="settings" [size]="20"></app-icon> Opciones avanzadas</span>
            <app-icon [name]="advanced ? 'x' : 'chevron'" [size]="18"></app-icon>
          </button>
          <ng-container *ngIf="advanced">
            <label class="switch-row">
              <div><strong>Responder con inteligencia artificial</strong>
                <span>Cuando un cliente pregunta algo que no está en "Respuestas del bot", la IA intenta contestar. Si la apagas, esas preguntas pasan a ti.</span></div>
              <span class="toggle"><input type="checkbox" [(ngModel)]="c.aiEnabled"><span></span></span>
            </label>
            <label class="ui-field">Minutos sin respuesta antes de pasar el cliente a ti
              <small>Si el bot no supo qué contestar y el cliente insiste dentro de este tiempo, te lo pasa.</small>
              <input type="number" min="0" max="60" [ngModel]="minutes" (ngModelChange)="setMinutes($event)">
            </label>
          </ng-container>
        </section>

        <div class="save"><button class="ui-btn block" (click)="save()" [disabled]="saving">
          <app-icon name="check" [size]="20"></app-icon> {{ saving ? 'Guardando…' : 'Guardar' }}</button></div>
      </ng-container>
    </div>

    <div class="ui-toast" *ngIf="toast" [class.error]="toastError">{{ toast }}</div>
  `,
  styles: [`
    .cfg { max-width: 760px; }
    .loading { display: flex; justify-content: center; padding: 48px; }
    .card { margin-bottom: 14px; display: flex; flex-direction: column; gap: 14px; }
    .sec-head { display: flex; gap: 12px; align-items: flex-start;
      h3 { margin: 0; } p { color: var(--color-text-secondary); font-size: 14px; line-height: 1.45; margin-top: 2px; } }
    .sec-icon { width: 42px; height: 42px; border-radius: 12px; flex-shrink: 0; display: grid; place-items: center;
      background: var(--color-primary-light); color: var(--color-primary-dark); }
    .facts { padding-left: 18px; display: flex; flex-direction: column; gap: 6px; color: var(--color-text-secondary); font-size: 14px; line-height: 1.45; }
    .warn { display: flex; gap: 6px; align-items: center; font-size: 14px; font-weight: 600; color: #9A4F05; }
    .preview { background: #EEF3F8; border-radius: 16px; padding: 12px; }
    .preview-label { display: block; font-size: 12px; font-weight: 700; color: var(--color-text-muted); margin-bottom: 6px; text-transform: uppercase; letter-spacing: .04em; }
    .bubble { background: #EAF4FE; border-radius: 16px 4px 16px 16px; padding: 10px 12px; margin-left: 12%; white-space: pre-wrap;
      font-size: 15px; line-height: 1.45; box-shadow: 0 1px 1px rgba(16,24,40,.08); }
    .how { font-size: 14px; color: var(--color-text-secondary);
      summary { cursor: pointer; font-weight: 600; color: var(--color-primary-dark); }
      ol { padding-left: 20px; margin-top: 8px; display: flex; flex-direction: column; gap: 4px; } }
    .adv-toggle { display: flex; align-items: center; justify-content: space-between; width: 100%; border: none; background: none;
      font-family: inherit; font-size: 16px; font-weight: 700; color: var(--color-brown); cursor: pointer; padding: 0;
      span { display: inline-flex; align-items: center; gap: 10px; } }
    .switch-row { display: flex; gap: 14px; align-items: center; justify-content: space-between; cursor: pointer;
      strong { display: block; color: var(--color-brown); } span { font-size: 14px; color: var(--color-text-secondary); line-height: 1.45; } }
    .toggle { flex-shrink: 0;
      input { position: absolute; opacity: 0; width: 0; height: 0; }
      > span { display: block; width: 48px; height: 28px; border-radius: 999px; background: #CBD5E1; position: relative; transition: background .15s;
        &::after { content: ''; position: absolute; top: 3px; left: 3px; width: 22px; height: 22px; border-radius: 50%; background: #fff;
          box-shadow: 0 1px 3px rgba(0,0,0,.2); transition: transform .15s; } }
      input:checked + span { background: var(--color-forest); &::after { transform: translateX(20px); } } }
    .save { margin-bottom: 20px; }
    @media (min-width: 768px) { .save { max-width: 320px; margin-left: auto; } }
  `]
})
export class BusinessConfigComponent implements OnInit {
  config: BusinessConfig | null = null;
  error = false;
  saving = false;
  advanced = false;
  toast = '';
  toastError = false;
  private toastTimer: any;

  constructor(private api: ApiService) {}

  ngOnInit(): void {
    this.api.getBusinessConfig().subscribe({
      next: r => {
        const c = r.data;
        // Mostrar el celular como se escribe en Colombia (sin el 57); al guardar se vuelve a agregar.
        const d = (c?.adminPhone || '').replace(/\D/g, '');
        if (c && d.length === 12 && d.startsWith('57')) c.adminPhone = d.substring(2);
        this.config = c;
      },
      error: () => this.error = true
    });
  }

  get minutes(): number { return Math.round((this.config?.humanDelaySeconds ?? 0) / 60); }

  setMinutes(v: number | string): void {
    if (this.config) this.config.humanDelaySeconds = Math.max(0, Math.round(Number(v) || 0)) * 60;
  }

  save(): void {
    if (!this.config) return;
    const c = this.config;
    if (c.googleReviewUrl && !/^https:\/\//i.test(c.googleReviewUrl.trim())) {
      this.show('El enlace de Google debe empezar por https://', true);
      return;
    }
    const digits = (c.adminPhone || '').replace(/\D/g, '');
    if (digits) c.adminPhone = digits.length === 10 ? '57' + digits : digits;
    this.saving = true;
    this.api.updateBusinessConfig(c).subscribe({
      next: r => { this.saving = false; if (r.data) this.config = r.data; this.show('Guardado. El bot ya usa los cambios.'); },
      error: e => { this.saving = false; this.show(e?.error?.message || 'No se pudo guardar. Intenta de nuevo.', true); }
    });
  }

  private show(text: string, isError = false): void {
    this.toast = text;
    this.toastError = isError;
    clearTimeout(this.toastTimer);
    this.toastTimer = setTimeout(() => this.toast = '', 3500);
  }
}

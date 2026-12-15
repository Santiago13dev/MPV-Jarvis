import { Component, OnInit } from '@angular/core';
import { ApiService } from '../../core/services/api.service';
import { AuthService } from '../../core/auth/auth.service';
import { SessionStatus } from '../../core/models/models';

/**
 * "Ajustes": todo lo que no es del día a día, explicado con palabras sencillas.
 * Cada opción dice para qué sirve, así nadie tiene que adivinar.
 */
@Component({
  selector: 'app-settings-hub',
  template: `
    <header class="head">
      <h1>Ajustes</h1>
      <p>Aquí se configura el bot. Normalmente solo se entra si algo cambia en el restaurante.</p>
    </header>

    <div class="grid">
      <a class="tile" routerLink="/whatsapp">
        <span class="ic" [class.ok]="waStatus === 'CONNECTED'" [class.bad]="waStatus && waStatus !== 'CONNECTED'">
          <app-icon name="whatsapp" [size]="24"></app-icon>
        </span>
        <span class="txt">
          <strong>Conexión de WhatsApp</strong>
          <span>Revisa que el bot esté conectado. Si se desconecta, aquí lo vuelves a conectar.</span>
          <em class="state" *ngIf="waStatus" [class.ok]="waStatus === 'CONNECTED'">
            {{ waStatus === 'CONNECTED' ? 'Conectado y respondiendo' : 'Desconectado: toca para reconectar' }}
          </em>
        </span>
        <app-icon name="chevron" [size]="20" class="go"></app-icon>
      </a>

      <a class="tile" routerLink="/faqs">
        <span class="ic"><app-icon name="help" [size]="24"></app-icon></span>
        <span class="txt">
          <strong>Respuestas del bot</strong>
          <span>Las preguntas que el bot responde solo: horarios, precios, parqueadero, mascotas…</span>
        </span>
        <app-icon name="chevron" [size]="20" class="go"></app-icon>
      </a>

      <a class="tile" routerLink="/config">
        <span class="ic"><app-icon name="settings" [size]="24"></app-icon></span>
        <span class="txt">
          <strong>Datos del restaurante</strong>
          <span>Saludo del bot, número del dueño y enlace de reseñas de Google.</span>
        </span>
        <app-icon name="chevron" [size]="20" class="go"></app-icon>
      </a>

      <a class="tile" routerLink="/metricas">
        <span class="ic"><app-icon name="chart" [size]="24"></app-icon></span>
        <span class="txt">
          <strong>Cómo va el bot</strong>
          <span>Cuántos mensajes respondió solo y cuántos pasaron a una persona.</span>
        </span>
        <app-icon name="chevron" [size]="20" class="go"></app-icon>
      </a>
    </div>

    <app-install-app mode="card" class="install-card"></app-install-app>

    <section class="help">
      <app-icon name="phone" [size]="22"></app-icon>
      <div>
        <strong>¿El dueño prefiere usar WhatsApp?</strong>
        <p>Desde su celular puede escribir <b>#ayuda</b> al WhatsApp del restaurante y ver todo lo que puede hacer sin abrir este panel.</p>
      </div>
    </section>

    <button class="logout" type="button" (click)="logout()">
      <app-icon name="logout" [size]="20"></app-icon> Cerrar sesión
    </button>
  `,
  styles: [`
    .install-card { display: block; margin: 18px 0 14px; }
    :host { display: block; max-width: 860px; margin: 0 auto; }
    .head { margin-bottom: 20px;
      h1 { font-family: var(--font-display); font-size: 30px; color: var(--color-brown); }
      p { color: var(--color-text-secondary); font-size: 15px; margin-top: 6px; } }
    .grid { display: grid; grid-template-columns: 1fr 1fr; gap: 14px; }
    @media (max-width: 760px) { .grid { grid-template-columns: 1fr; } }
    .tile {
      display: flex; align-items: center; gap: 16px; padding: 18px; border-radius: 20px;
      background: var(--color-bg-card); border: 1px solid var(--color-border);
      box-shadow: 0 1px 2px rgba(16,24,40,.04), 0 8px 24px rgba(16,24,40,.05);
      color: inherit; text-decoration: none !important; transition: transform .15s, box-shadow .15s;
      &:hover { transform: translateY(-2px); box-shadow: 0 12px 28px rgba(16,24,40,.09); }
      &:active { transform: scale(.99); }
    }
    .ic { width: 52px; height: 52px; border-radius: 16px; flex-shrink: 0; display: grid; place-items: center;
      background: var(--color-primary-light); color: var(--color-primary);
      &.ok { background: var(--color-forest-light); color: var(--color-forest); }
      &.bad { background: #FDE4E2; color: var(--color-error); } }
    .txt { flex: 1; display: flex; flex-direction: column; gap: 4px; min-width: 0;
      strong { font-size: 17px; color: var(--color-brown); }
      span { font-size: 14px; color: var(--color-text-secondary); line-height: 1.45; } }
    .state { font-style: normal; font-size: 13px; font-weight: 700; color: var(--color-error); &.ok { color: var(--color-forest); } }
    .go { color: var(--color-text-muted); }
    .help { display: flex; gap: 14px; margin-top: 18px; padding: 18px; border-radius: 20px;
      background: var(--color-accent-light); color: var(--color-warning);
      strong { color: var(--color-brown); font-size: 15px; }
      p { color: var(--color-text-secondary); font-size: 14px; margin-top: 4px; line-height: 1.45; }
      b { color: var(--color-brown); } }
    .logout { margin: 22px auto 0; display: flex; align-items: center; gap: 8px; padding: 14px 22px;
      border-radius: 14px; border: 1px solid var(--color-border); background: var(--color-bg-card);
      color: var(--color-error); font-family: inherit; font-size: 15px; font-weight: 600; cursor: pointer; }
  `]
})
export class SettingsHubComponent implements OnInit {
  waStatus: SessionStatus | null = null;

  constructor(private api: ApiService, private auth: AuthService) {}

  ngOnInit(): void {
    this.api.getSessionStatus().subscribe({ next: r => this.waStatus = r.data?.status ?? null, error: () => {} });
  }

  logout(): void {
    this.auth.logout();
  }
}

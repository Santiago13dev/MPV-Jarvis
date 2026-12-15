import { Component, Input, OnInit } from '@angular/core';

type Platform = 'installed' | 'ios' | 'android' | 'desktop';

/**
 * "Tener el panel como app": explica en 3 pasos cómo agregarlo a la pantalla de inicio.
 * En iPhone/iPad (Safari) se hace con Compartir → "Agregar a inicio"; en Android/Chrome sale un botón "Instalar".
 * mode="banner": aviso en "Hoy" que se puede cerrar. mode="card": siempre visible (Ajustes).
 */
@Component({
  selector: 'app-install-app',
  template: `
    <section class="install" *ngIf="visible" [class.banner]="mode === 'banner'">
      <img class="icon" src="icons/apple-touch-icon.png" alt="" width="180" height="180">
      <div class="body">
        <ng-container *ngIf="platform === 'installed'">
          <strong>Ya tienes la app instalada</strong>
          <p>Ábrela desde el ícono de El Bendito Chicharrón en tu pantalla de inicio.</p>
        </ng-container>

        <ng-container *ngIf="platform === 'ios'">
          <strong>Tenla como app en tu {{ device }}</strong>
          <ol>
            <li>Abre esta página en <b>Safari</b> y toca <span class="key"><app-icon name="share" [size]="16"></app-icon> Compartir</span> (abajo o arriba).</li>
            <li>Baja y toca <span class="key"><app-icon name="plusSquare" [size]="16"></app-icon> Agregar a inicio</span>.</li>
            <li>Toca <b>Agregar</b>. Listo: queda el ícono con el logo, como cualquier app.</li>
          </ol>
        </ng-container>

        <ng-container *ngIf="platform === 'android'">
          <strong>Tenla como app en tu celular</strong>
          <p *ngIf="canPrompt">Toca "Instalar" y queda el ícono con el logo en tu pantalla de inicio.</p>
          <ol *ngIf="!canPrompt">
            <li>En Chrome toca los tres puntos <b>⋮</b> arriba a la derecha.</li>
            <li>Toca <b>Instalar app</b> o <b>Agregar a pantalla principal</b>.</li>
            <li>Confirma. Queda el ícono con el logo como cualquier app.</li>
          </ol>
          <button *ngIf="canPrompt" class="ui-btn small" (click)="install()"><app-icon name="phone2" [size]="18"></app-icon> Instalar</button>
        </ng-container>

        <ng-container *ngIf="platform === 'desktop'">
          <strong>Tenla como app en el computador</strong>
          <p *ngIf="canPrompt">Toca "Instalar" y se abre en su propia ventana, con el logo.</p>
          <p *ngIf="!canPrompt">En Chrome o Edge, toca el ícono de instalar en la barra de direcciones (o el menú ⋮ → <b>Instalar</b>).
            En el celular, abre esta misma página y sigue los pasos que aparecen.</p>
          <button *ngIf="canPrompt" class="ui-btn small" (click)="install()">Instalar</button>
        </ng-container>
      </div>
      <button *ngIf="mode === 'banner'" class="close" (click)="dismiss()" aria-label="Cerrar">
        <app-icon name="x" [size]="20"></app-icon>
      </button>
    </section>
  `,
  styles: [`
    .install { position: relative; display: flex; gap: 14px; align-items: flex-start; padding: 16px; border-radius: 22px;
      background: linear-gradient(135deg, #FFFFFF 0%, #EAF6FF 100%); border: 1px solid #CFE6FB;
      box-shadow: 0 1px 2px rgba(16,24,40,.04), 0 8px 24px rgba(16,24,40,.05); overflow: hidden;
      &::after { content: ''; position: absolute; left: 0; right: 0; bottom: 0; height: 4px; background: var(--rainbow); } }
    .icon { width: 60px; height: 60px; border-radius: 14px; flex-shrink: 0; box-shadow: 0 6px 14px rgba(16,24,40,.15); }
    .body { flex: 1; min-width: 0; display: flex; flex-direction: column; gap: 8px; padding-right: 22px;
      strong { font-family: var(--font-display); font-size: 19px; font-weight: 600; color: var(--color-brown); }
      p { font-size: 15px; color: var(--color-text-secondary); line-height: 1.45; }
      ol { padding-left: 20px; display: flex; flex-direction: column; gap: 6px; font-size: 15px; line-height: 1.5; color: var(--color-text-primary); }
      .ui-btn { align-self: flex-start; } }
    .key { display: inline-flex; align-items: center; gap: 4px; padding: 1px 8px; border-radius: 8px; background: #fff;
      border: 1px solid var(--color-border); font-weight: 600; white-space: nowrap; vertical-align: middle; }
    .close { position: absolute; top: 8px; right: 8px; width: 40px; height: 40px; border-radius: 12px; border: none; background: transparent;
      color: var(--color-text-muted); cursor: pointer; display: grid; place-items: center; }
  `]
})
export class InstallAppComponent implements OnInit {
  @Input() mode: 'banner' | 'card' = 'card';
  platform: Platform = 'desktop';
  device = 'iPhone';
  visible = false;

  private static readonly KEY = 'bendito_install_hint_closed';

  ngOnInit(): void {
    const nav = navigator as Navigator & { standalone?: boolean };
    const ua = navigator.userAgent || '';
    const standalone = window.matchMedia?.('(display-mode: standalone)').matches || nav.standalone === true;
    const iPad = /iPad/.test(ua) || (/Macintosh/.test(ua) && navigator.maxTouchPoints > 1);
    if (standalone) this.platform = 'installed';
    else if (/iPhone|iPod/.test(ua) || iPad) { this.platform = 'ios'; this.device = iPad ? 'iPad' : 'iPhone'; }
    else if (/Android/.test(ua)) this.platform = 'android';
    else this.platform = 'desktop';

    if (this.mode === 'card') { this.visible = true; return; }
    // El aviso de "Hoy" solo sale en el celular, si no está instalada y no lo cerraron antes.
    let closed = false;
    try { closed = localStorage.getItem(InstallAppComponent.KEY) === '1'; } catch { /* sin almacenamiento */ }
    this.visible = !closed && (this.platform === 'ios' || this.platform === 'android');
  }

  get canPrompt(): boolean { return !!(window as any).__installPrompt; }

  async install(): Promise<void> {
    const p = (window as any).__installPrompt;
    if (!p) return;
    p.prompt();
    try { await p.userChoice; } catch { /* ignore */ }
    (window as any).__installPrompt = null;
  }

  dismiss(): void {
    this.visible = false;
    try { localStorage.setItem(InstallAppComponent.KEY, '1'); } catch { /* ignore */ }
  }
}

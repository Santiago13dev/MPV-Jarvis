import { Component } from '@angular/core';
import { NavigationEnd, Router } from '@angular/router';
import { filter } from 'rxjs';
import { AuthService } from '../../core/auth/auth.service';
import { AuthUser } from '../../core/models/models';

/** Rutas que viven dentro de "Ajustes": el menú marca Ajustes como activo en todas ellas. */
const SETTINGS_ROUTES = ['/ajustes', '/whatsapp', '/faqs', '/config', '/metricas'];

/**
 * Menú principal. Solo 4 opciones con nombres simples para que cualquier persona lo entienda:
 * Hoy · Chats · Reservas · Ajustes. En el computador va a la izquierda; en el celular, abajo.
 */
@Component({
  selector: 'app-sidebar',
  template: `
    <!-- Computador -->
    <aside class="sidebar">
      <div class="brand">
        <span class="brand-mark">B</span>
        <span class="brand-text">
          <span class="brand-name">Bendito Chicharrón</span>
          <span class="brand-sub">Panel del restaurante</span>
        </span>
      </div>

      <nav class="nav">
        <a *ngFor="let item of items" [routerLink]="item.link" class="nav-item"
           [class.active]="isActive(item.link)">
          <app-icon [name]="item.icon" [size]="22"></app-icon>
          <span class="nav-text">
            <span class="nav-label">{{ item.label }}</span>
            <span class="nav-hint">{{ item.hint }}</span>
          </span>
        </a>
      </nav>

      <div class="sidebar-footer">
        <div class="user-avatar">{{ userInitial }}</div>
        <div class="user-details">
          <div class="user-name">{{ user?.fullName || 'Administrador' }}</div>
          <button class="logout" type="button" (click)="logout()">Cerrar sesión</button>
        </div>
      </div>
    </aside>

    <!-- Celular -->
    <nav class="mobile-nav">
      <a *ngFor="let item of items" [routerLink]="item.link" class="mnav-item" [class.active]="isActive(item.link)">
        <span class="mnav-pill"><app-icon [name]="item.icon" [size]="22"></app-icon></span>
        <span class="mnav-label">{{ item.label }}</span>
      </a>
    </nav>
  `,
  styles: [`
    /* El host se estira a lo alto del layout para que la barra lateral llegue hasta abajo */
    :host { display: flex; flex-shrink: 0; }

    .sidebar {
      width: var(--sidebar-width);
      background: var(--color-bg-card);
      border-right: 1px solid var(--color-border);
      display: flex; flex-direction: column;
      padding: 20px 14px;
    }
    @media (max-width: 767px) { .sidebar { display: none; } }

    .brand { display: flex; align-items: center; gap: 12px; padding: 4px 8px 22px; }
    .brand-mark {
      width: 44px; height: 44px; border-radius: 14px; flex-shrink: 0; display: grid; place-items: center;
      background: linear-gradient(140deg, #E46A3B, #B5431F); color: #fff;
      font-family: var(--font-display); font-size: 24px; font-weight: 700;
      box-shadow: 0 6px 16px rgba(181, 67, 31, 0.3);
    }
    .brand-text { display: flex; flex-direction: column; min-width: 0; }
    .brand-name { font-family: var(--font-display); font-size: 18px; font-weight: 700; color: var(--color-brown); line-height: 1.15; }
    .brand-sub { font-size: 12px; color: var(--color-text-muted); }

    .nav { flex: 1; display: flex; flex-direction: column; gap: 4px; }
    .nav-item {
      display: flex; align-items: center; gap: 14px; padding: 12px 14px; border-radius: 14px;
      color: var(--color-text-secondary); text-decoration: none !important;
      transition: background .15s, color .15s;
      app-icon { color: var(--color-text-muted); }
      &:hover { background: var(--color-bg); color: var(--color-text-primary); }
      &.active {
        background: var(--color-primary-light); color: var(--color-primary-dark);
        app-icon { color: var(--color-primary); }
        .nav-hint { color: var(--color-primary-dark); opacity: .75; }
      }
    }
    .nav-text { display: flex; flex-direction: column; min-width: 0; }
    .nav-label { font-size: 15px; font-weight: 600; }
    .nav-hint { font-size: 12px; color: var(--color-text-muted); white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }

    .sidebar-footer {
      display: flex; align-items: center; gap: 12px; padding: 14px 10px 0; margin-top: 12px;
      border-top: 1px solid var(--color-border);
    }
    .user-avatar {
      width: 38px; height: 38px; border-radius: 50%; flex-shrink: 0; display: grid; place-items: center;
      background: var(--color-bg-input); color: var(--color-brown); font-weight: 700;
    }
    .user-details { min-width: 0; }
    .user-name { font-size: 14px; font-weight: 600; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
    .logout {
      border: none; background: none; padding: 0; cursor: pointer; font-family: inherit;
      font-size: 12px; color: var(--color-text-muted); text-decoration: underline;
      &:hover { color: var(--color-error); }
    }

    /* ── Celular: barra inferior de 4 botones grandes ── */
    .mobile-nav { display: none; }
    @media (max-width: 767px) {
      .mobile-nav {
        display: flex; position: fixed; left: 0; right: 0; bottom: 0; z-index: 200;
        height: calc(var(--bottom-nav-height) + var(--safe-bottom));
        padding: 6px 8px var(--safe-bottom);
        background: rgba(255, 255, 255, 0.96); backdrop-filter: blur(12px);
        border-top: 1px solid var(--color-border);
        box-shadow: 0 -6px 20px rgba(43, 27, 16, 0.06);
      }
      .mnav-item {
        flex: 1; display: flex; flex-direction: column; align-items: center; justify-content: center; gap: 2px;
        color: var(--color-text-secondary); text-decoration: none !important; min-height: 48px;
        -webkit-tap-highlight-color: transparent;
      }
      .mnav-pill {
        width: 56px; height: 30px; border-radius: 999px; display: grid; place-items: center;
        transition: background .15s;
      }
      .mnav-label { font-size: 12px; font-weight: 600; }
      .mnav-item.active {
        color: var(--color-primary-dark);
        .mnav-pill { background: var(--color-primary-light); color: var(--color-primary); }
      }
    }
  `]
})
export class SidebarComponent {
  user: AuthUser | null;
  userInitial: string;
  private url = '';

  readonly items = [
    { link: '/dashboard',     icon: 'home',     label: 'Hoy',      hint: 'Lo que pasa hoy' },
    { link: '/conversations', icon: 'chat',     label: 'Chats',    hint: 'Mensajes de clientes' },
    { link: '/reservations',  icon: 'calendar', label: 'Reservas', hint: 'Todas las reservas' },
    { link: '/ajustes',       icon: 'settings', label: 'Ajustes',  hint: 'Conexión y datos' },
  ];

  constructor(private authService: AuthService, private router: Router) {
    this.user = this.authService.getCurrentUser();
    this.userInitial = (this.user?.fullName || 'A').charAt(0).toUpperCase();
    this.url = this.router.url;
    this.router.events.pipe(filter(e => e instanceof NavigationEnd))
      .subscribe(e => this.url = (e as NavigationEnd).urlAfterRedirects);
  }

  isActive(link: string): boolean {
    const path = this.url.split('?')[0];
    if (link === '/ajustes') return SETTINGS_ROUTES.some(r => path === r || path.startsWith(r + '/'));
    return path === link || path.startsWith(link + '/');
  }

  logout(): void {
    this.authService.logout();
  }
}

import { Component, OnInit } from '@angular/core';
import { AuthService } from '../../core/auth/auth.service';
import { WebSocketService } from '../../core/services/websocket.service';
import { PushNotificationService } from '../../core/services/push-notification.service';

@Component({
  selector: 'app-dashboard-layout',
  template: `
    <div class="layout">
      <app-sidebar></app-sidebar>
      <div class="main">
        <app-topbar></app-topbar>
        <div class="content">
          <router-outlet></router-outlet>
        </div>
      </div>
    </div>
  `,
  styles: [`
    .layout {
      display: flex;
      height: 100vh;
      height: 100dvh;
      overflow: hidden;
      background: var(--color-bg);
    }
    .main {
      flex: 1;
      display: flex;
      flex-direction: column;
      overflow: hidden;
      min-width: 0;
    }
    .content {
      flex: 1;
      overflow-y: auto;
      -webkit-overflow-scrolling: touch;
      padding: var(--content-padding);
    }

    /* En móvil la navegación pasa de sidebar lateral a barra inferior:
       se deja espacio para que el contenido no quede tapado. */
    @media (max-width: 767px) {
      .content {
        padding-bottom: calc(var(--bottom-nav-height) + var(--safe-bottom) + var(--spacing-md));
      }
    }
  `]
})
export class DashboardLayoutComponent implements OnInit {
  constructor(
    private authService: AuthService,
    private wsService: WebSocketService,
    private pushService: PushNotificationService
  ) {}

  ngOnInit(): void {
    const token = this.authService.getToken();
    if (token) {
      this.wsService.connect(token);
      // Registrar service worker + sincronizar suscripción push existente
      this.pushService.init().catch(() => undefined);
    }
  }
}

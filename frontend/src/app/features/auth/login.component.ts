import { Component } from '@angular/core';
import { FormBuilder, FormGroup, Validators } from '@angular/forms';
import { Router } from '@angular/router';
import { AuthService } from '../../core/auth/auth.service';

@Component({
  selector: 'app-login',
  template: `
    <div class="login">
      <!-- Marca -->
      <section class="brand">
        <span class="rainbow"></span>
        <img class="logo" src="brand/logo.png" alt="El Bendito Chicharrón" width="1000" height="511">
        <p class="tagline">Tu restaurante, siempre atendido.</p>
        <ul class="perks">
          <li><app-icon name="chat" [size]="18"></app-icon> El bot responde por WhatsApp día y noche</li>
          <li><app-icon name="calendar" [size]="18"></app-icon> Reservas y pagos en un solo lugar</li>
          <li><app-icon name="star" [size]="18"></app-icon> Clientes felices, más reseñas en Google</li>
        </ul>
      </section>

      <!-- Entrar -->
      <section class="form-side">
        <div class="card login-card">
          <h1>¡Hola de nuevo!</h1>
          <p class="sub">Entra con tu correo y tu contraseña.</p>

          <form [formGroup]="form" (ngSubmit)="login()">
            <label class="ui-field">Correo
              <input type="email" formControlName="email" placeholder="tucorreo@gmail.com" autocomplete="email" inputmode="email">
            </label>
            <label class="ui-field">Contraseña
              <span class="pw">
                <input [type]="showPassword ? 'text' : 'password'" formControlName="password" placeholder="Tu contraseña" autocomplete="current-password">
                <button type="button" (click)="showPassword = !showPassword" [attr.aria-label]="showPassword ? 'Ocultar contraseña' : 'Ver contraseña'">
                  {{ showPassword ? 'Ocultar' : 'Ver' }}
                </button>
              </span>
            </label>

            <p class="error" *ngIf="error"><app-icon name="alert" [size]="18"></app-icon> {{ error }}</p>

            <button class="ui-btn block" type="submit" [disabled]="loading || form.invalid">
              <span *ngIf="loading" class="spinner white"></span>
              {{ loading ? 'Entrando…' : 'Entrar' }}
            </button>
          </form>
        </div>
        <p class="foot">El Bendito Chicharrón · Panel del restaurante</p>
      </section>
    </div>
  `,
  styles: [`
    .login { min-height: 100vh; min-height: 100dvh; display: grid; grid-template-columns: 1.1fr 1fr; background: var(--color-bg); }
    .brand { position: relative; display: flex; flex-direction: column; justify-content: center; align-items: center; gap: 22px;
      padding: 48px; overflow: hidden; text-align: center;
      background: radial-gradient(120% 90% at 50% 30%, #FFFFFF 0%, #EAF6FF 45%, #CDEBFF 100%); }
    .rainbow { position: absolute; left: 0; right: 0; bottom: 0; height: 8px; background: var(--rainbow); }
    .logo { width: min(520px, 90%); height: auto; filter: drop-shadow(0 14px 22px rgba(16,24,40,.12)); }
    .tagline { font-family: var(--font-display); font-size: 26px; font-weight: 600; color: var(--color-brown); }
    .perks { list-style: none; display: flex; flex-direction: column; gap: 10px; text-align: left;
      li { display: flex; align-items: center; gap: 10px; font-size: 15px; color: var(--color-text-secondary);
        app-icon { color: var(--color-primary); } } }
    .form-side { display: flex; flex-direction: column; justify-content: center; align-items: center; padding: 40px 24px; gap: 16px; }
    .login-card { width: 100%; max-width: 420px; padding: 32px 28px;
      h1 { font-family: var(--font-display); font-size: 30px; color: var(--color-brown); }
      .sub { color: var(--color-text-secondary); margin: 6px 0 22px; } }
    form { display: flex; flex-direction: column; gap: 16px; }
    .pw { position: relative; display: block;
      input { padding-right: 84px; }
      button { position: absolute; right: 8px; top: 50%; transform: translateY(-50%); border: none; background: var(--color-bg-input);
        border-radius: 10px; padding: 8px 12px; font-family: inherit; font-size: 14px; font-weight: 600; color: var(--color-text-secondary); cursor: pointer; } }
    .error { display: flex; gap: 8px; align-items: flex-start; padding: 12px 14px; border-radius: 12px; background: #FDE4E2;
      color: var(--color-error); font-size: 15px; font-weight: 500; line-height: 1.4; }
    .spinner.white { border-color: rgba(255,255,255,.4); border-top-color: #fff; }
    .foot { font-size: 13px; color: var(--color-text-muted); }

    @media (max-width: 900px) {
      .login { grid-template-columns: 1fr; grid-template-rows: auto 1fr; }
      .brand { padding: calc(28px + var(--safe-top)) 24px 30px; gap: 10px; }
      .logo { width: min(320px, 82%); }
      .tagline { font-size: 20px; }
      .perks { display: none; }
      .form-side { justify-content: flex-start; padding: 22px 16px calc(24px + var(--safe-bottom)); }
      .login-card { padding: 24px 20px; h1 { font-size: 26px; } }
    }
  `]
})
export class LoginComponent {
  form: FormGroup;
  loading = false;
  error = '';
  showPassword = false;

  constructor(
    private fb: FormBuilder,
    private authService: AuthService,
    private router: Router
  ) {
    // Si ya está logueado, redirigir
    if (this.authService.isLoggedIn()) {
      this.router.navigate(['/dashboard']);
    }

    this.form = this.fb.group({
      email:    ['', [Validators.required, Validators.email]],
      password: ['', [Validators.required, Validators.minLength(4)]]
    });
  }

  login(): void {
    if (this.form.invalid) return;
    this.loading = true;
    this.error = '';

    this.authService.login(this.form.value).subscribe({
      next: () => this.router.navigate(['/dashboard']),
      error: (err) => {
        this.error = err.status === 401
          ? 'El correo o la contraseña no coinciden. Revísalos e intenta de nuevo.'
          : err.status === 429
            ? 'Demasiados intentos. Espera unos minutos y vuelve a intentar.'
            : 'No hay conexión con el servidor. Revisa el internet e intenta de nuevo.';
        this.loading = false;
      }
    });
  }
}

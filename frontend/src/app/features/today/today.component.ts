import { Component, OnDestroy, OnInit } from '@angular/core';
import { DomSanitizer, SafeUrl } from '@angular/platform-browser';
import { Subject, Subscription, debounceTime, merge } from 'rxjs';
import { ApiService } from '../../core/services/api.service';
import { AuthService } from '../../core/auth/auth.service';
import { WebSocketService } from '../../core/services/websocket.service';
import {
  CelebrationType, Reservation, ReservationStatus, SessionStatus, TodaySummary
} from '../../core/models/models';

type SheetKind = 'receipt' | 'reject' | 'markPaid' | null;

/**
 * "Hoy": la pantalla de inicio, pensada para que cualquier persona la entienda sin explicación.
 * Arriba un resumen en una frase; luego lo que necesita atención (con un solo botón claro por tarjeta);
 * la agenda del día por hora y las reseñas. En el computador: agenda a la izquierda, pendientes a la derecha.
 */
@Component({
  selector: 'app-today',
  template: `
    <div class="loading" *ngIf="loading && !data"><div class="spinner"></div></div>

    <div class="notice bad" *ngIf="error && !data">
      <app-icon name="alert" [size]="22"></app-icon>
      <div><strong>No pude cargar la información.</strong><p>Revisa el internet e intenta de nuevo.</p></div>
      <button class="btn-pill" (click)="load()">Reintentar</button>
    </div>

    <div class="page" *ngIf="data as d">

      <!-- ── Resumen ───────────────────────────────────────── -->
      <section class="hero">
        <p class="hero-date">{{ dateLabel }}</p>
        <h1>{{ greeting }}{{ firstName ? ', ' + firstName : '' }}</h1>
        <p class="hero-line">{{ summaryLine }}</p>
        <div class="hero-stats">
          <div><strong>{{ d.reservations.length }}</strong><span>{{ d.reservations.length === 1 ? 'reserva' : 'reservas' }}</span></div>
          <div><strong>{{ d.people }}</strong><span>personas</span></div>
          <div><strong>{{ d.tomorrow.reservations }}</strong><span>mañana</span></div>
        </div>
      </section>

      <!-- Bot desconectado: lo más urgente de todo -->
      <app-install-app mode="banner" class="install"></app-install-app>

      <a class="notice bad wa" routerLink="/whatsapp" *ngIf="waStatus && waStatus !== 'CONNECTED'">
        <app-icon name="alert" [size]="22"></app-icon>
        <div>
          <strong>El bot no está respondiendo</strong>
          <p>WhatsApp está desconectado. Toca aquí para volver a conectarlo.</p>
        </div>
        <app-icon name="chevron" [size]="20"></app-icon>
      </a>

      <!-- ── Pendientes ────────────────────────────────────── -->
      <section class="col-side">
        <div class="section-head">
          <h2>Pendientes</h2>
          <span class="badge-count" *ngIf="pendingCount">{{ pendingCount }}</span>
        </div>

        <div class="all-good" *ngIf="!pendingCount">
          <span class="check"><app-icon name="check" [size]="22" [stroke]="2.5"></app-icon></span>
          <div>
            <strong>Todo al día</strong>
            <p>No tienes nada pendiente. El bot está atendiendo a los clientes.</p>
          </div>
        </div>

        <article class="task" *ngFor="let c of d.waitingChats">
          <p class="task-kind red"><app-icon name="chat" [size]="16"></app-icon> Cliente esperando tu respuesta</p>
          <div class="task-who">
            <span class="avatar">{{ initial(c.name) }}</span>
            <div>
              <strong>{{ c.name }}</strong>
              <span class="sub">{{ c.handoffNumber ? 'Chat #' + c.handoffNumber + ' · ' : '' }}hace {{ ago(c.lastMessageAt) }}</span>
            </div>
          </div>
          <p class="bubble" *ngIf="c.lastMessage">{{ c.lastMessageFrom === 'OUTBOUND' ? 'Tú: ' : '' }}{{ c.lastMessage }}</p>
          <a class="btn-big primary" [routerLink]="['/conversations', c.conversationId]">
            <app-icon name="chat" [size]="20"></app-icon> Responder
          </a>
        </article>

        <article class="task" *ngFor="let r of d.receiptsToReview">
          <p class="task-kind amber"><app-icon name="receipt" [size]="16"></app-icon> Pago por revisar</p>
          <div class="task-who">
            <span class="avatar amber">{{ initial(r.customerName) }}</span>
            <div>
              <strong>{{ r.customerName }}</strong>
              <span class="sub">Reserva #{{ r.reservationNumber }} · {{ fmtDate(r.date) }}, {{ fmtTime(r.time) }}</span>
            </div>
            <span class="amount">{{ money(r.totalPrice) }}</span>
          </div>
          <button class="btn-big primary" (click)="openReceipt(r)" [disabled]="busy[r.id]">
            <app-icon name="eye" [size]="20"></app-icon> Revisar pago
          </button>
        </article>
      </section>

      <!-- ── Agenda de hoy ─────────────────────────────────── -->
      <section class="col-main">
        <div class="section-head">
          <h2>Reservas de hoy</h2>
          <span class="muted" *ngIf="d.reservations.length">{{ d.people }} personas en total</span>
        </div>

        <div class="empty" *ngIf="!d.reservations.length">
          <app-icon name="calendar" [size]="32"></app-icon>
          <strong>Hoy no hay reservas</strong>
          <p *ngIf="d.tomorrow.reservations">Mañana vienen {{ d.tomorrow.reservations }}
            {{ d.tomorrow.reservations === 1 ? 'reserva' : 'reservas' }} ({{ d.tomorrow.people }} personas).</p>
          <a class="link" routerLink="/reservations">Ver todas las reservas</a>
        </div>

        <div class="hour" *ngFor="let g of groups">
          <div class="hour-head">
            <span class="hour-time">{{ g.label }}</span>
            <span class="hour-line"></span>
            <span class="hour-people">{{ g.people }} {{ g.people === 1 ? 'persona' : 'personas' }}</span>
          </div>

          <article class="res" *ngFor="let r of g.items" [class.vip]="r.reservationType === 'VIP'">
            <div class="res-top">
              <div class="res-name">
                <strong>{{ r.customerName }}</strong>
                <span class="res-sub">
                  {{ r.partySize }} {{ r.partySize === 1 ? 'persona' : 'personas' }}
                  <ng-container *ngIf="isCelebration(r.celebrationType)"> · {{ celebrationLabel(r.celebrationType) }}</ng-container>
                </span>
              </div>
              <span class="state" [ngClass]="stateClass(r)"><i></i>{{ stateLabel(r) }}</span>
            </div>
            <div class="res-tags" *ngIf="r.reservationType === 'VIP'">
              <span class="tag-vip"><app-icon name="crown" [size]="14"></app-icon> Espacio VIP</span>
            </div>
            <div class="res-actions">
              <a *ngIf="waLink(r.phoneNumber) as link" class="btn-small" [href]="link" target="_blank" rel="noopener">
                <app-icon name="whatsapp" [size]="18"></app-icon> Escribirle
              </a>
              <button *ngIf="r.status === 'PAYMENT_RECEIPT_SENT'" class="btn-small blue" (click)="openReceipt(r)">
                <app-icon name="eye" [size]="18"></app-icon> Revisar pago
              </button>
              <button *ngIf="r.status === 'PENDING' || r.status === 'PAYMENT_PENDING'" class="btn-small green"
                      (click)="askMarkPaid(r)" [disabled]="busy[r.id]">
                <app-icon name="check" [size]="18"></app-icon> Ya pagó
              </button>
              <span class="res-num">#{{ r.reservationNumber }}</span>
            </div>
          </article>
        </div>
      </section>

      <!-- ── Reseñas ───────────────────────────────────────── -->
      <section class="col-side reviews" *ngIf="d.ratingCount">
        <div class="section-head"><h2>Lo que dicen los clientes</h2></div>
        <div class="rating-card">
          <div class="rating-big">{{ d.averageRating }}</div>
          <div>
            <div class="stars big"><span *ngFor="let s of [1,2,3,4,5]" [class.on]="s <= roundAvg">★</span></div>
            <p class="muted">Promedio de {{ d.ratingCount }} {{ d.ratingCount === 1 ? 'calificación' : 'calificaciones' }} (último mes)</p>
          </div>
        </div>
        <article class="review" *ngFor="let rv of d.recentReviews" [class.low]="rv.rating <= 3">
          <div class="review-top">
            <strong>{{ rv.customerName }}</strong>
            <span class="stars"><span *ngFor="let s of [1,2,3,4,5]" [class.on]="s <= rv.rating">★</span></span>
          </div>
          <p *ngIf="rv.comment">"{{ rv.comment }}"</p>
          <p class="hint" *ngIf="rv.rating <= 3 && !rv.comment">Calificó bajo. El bot le preguntó qué pasó.</p>
        </article>
      </section>
    </div>

    <!-- ── Hojas (ventanas) ──────────────────────────────────── -->
    <div class="sheet-bg" *ngIf="sheet" (click)="closeSheet()">
      <div class="sheet" (click)="$event.stopPropagation()">
        <span class="sheet-handle"></span>

        <!-- Revisar comprobante -->
        <ng-container *ngIf="sheet === 'receipt' && target">
          <h3>Pago de {{ target.customerName }}</h3>
          <p class="sheet-sub">Reserva #{{ target.reservationNumber }} · {{ money(target.totalPrice) }}</p>
          <div class="receipt-box">
            <div class="spinner" *ngIf="!receiptUrl && !receiptError"></div>
            <p *ngIf="receiptError" class="muted">No pude abrir el comprobante.</p>
            <img *ngIf="receiptUrl && receiptIsImage" [src]="receiptUrl" alt="Comprobante de pago">
            <a *ngIf="receiptUrl && !receiptIsImage" class="btn-small" [href]="receiptUrl" target="_blank" rel="noopener">Abrir el PDF</a>
          </div>
          <p class="question">¿El dinero ya llegó a la cuenta del restaurante (Nequi o Llave)?</p>
          <div class="sheet-actions">
            <button class="btn-big ghost" (click)="sheet = 'reject'">No, rechazar</button>
            <button class="btn-big green" (click)="approve(target)" [disabled]="busy[target.id]">
              <app-icon name="check" [size]="20"></app-icon> Sí, el pago llegó
            </button>
          </div>
        </ng-container>

        <!-- Rechazar con motivo -->
        <ng-container *ngIf="sheet === 'reject' && target">
          <h3>¿Por qué no es válido?</h3>
          <p class="sheet-sub">Le enviaremos este motivo a {{ target.customerName }} y le pediremos otro comprobante.</p>
          <div class="reasons">
            <button *ngFor="let rs of rejectReasons" class="reason" [class.on]="rejectNote === rs" (click)="rejectNote = rs">{{ rs }}</button>
          </div>
          <textarea class="note" rows="2" [(ngModel)]="rejectNote" placeholder="O escribe otro motivo"></textarea>
          <div class="sheet-actions">
            <button class="btn-big ghost" (click)="closeSheet()">Cancelar</button>
            <button class="btn-big red" (click)="reject(target)" [disabled]="!rejectNote.trim() || busy[target.id]">
              Rechazar y avisar
            </button>
          </div>
        </ng-container>

        <!-- Marcar pagada sin comprobante -->
        <ng-container *ngIf="sheet === 'markPaid' && target">
          <h3>¿{{ target.customerName }} ya pagó?</h3>
          <p class="sheet-sub">Úsalo si recibiste el pago por otro medio (efectivo, transferencia). La reserva quedará
            <b>confirmada</b> y le avisaremos al cliente por WhatsApp.</p>
          <div class="sheet-actions">
            <button class="btn-big ghost" (click)="closeSheet()">Todavía no</button>
            <button class="btn-big green" (click)="approve(target)" [disabled]="busy[target.id]">
              <app-icon name="check" [size]="20"></app-icon> Sí, ya pagó
            </button>
          </div>
        </ng-container>
      </div>
    </div>

    <div class="toast" *ngIf="toast" [class.error]="toastError">
      <app-icon [name]="toastError ? 'alert' : 'check'" [size]="18"></app-icon> {{ toast }}
    </div>
  `,
  styles: [`
    :host { display: block; max-width: 1180px; margin: 0 auto; padding-bottom: 28px; font-size: 15px; }
    .loading { display: flex; justify-content: center; padding: 64px 0; }
    .muted { color: var(--color-text-secondary); font-size: 14px; }

    /* Distribución: celular = una columna; computador = agenda | pendientes y reseñas */
    .page { display: grid; gap: 18px; grid-template-columns: minmax(0, 1fr);
      grid-template-areas: "hero" "install" "wa" "side" "main" "reviews"; }
    .install { grid-area: install; display: block; } .install:empty { display: none; }
    .hero { grid-area: hero; } .wa { grid-area: wa; } .col-main { grid-area: main; }
    .col-side { grid-area: side; } .col-side.reviews { grid-area: reviews; }
    @media (min-width: 1100px) {
      .page { grid-template-columns: minmax(0, 1.55fr) minmax(320px, 1fr); column-gap: 24px;
        grid-template-areas: "hero hero" "install install" "wa wa" "main side" "main reviews"; align-items: start;
        /* la agenda es larga: la fila flexible absorbe su altura y las reseñas quedan pegadas a los pendientes */
        grid-template-rows: auto auto auto auto 1fr; }
      .col-side.reviews { margin-top: 4px; }
    }

    /* ── Resumen ── */
    .hero {
      position: relative; overflow: hidden; border-radius: 26px; padding: 24px 24px 26px; color: #fff;
      background: radial-gradient(120% 140% at 100% 0%, #6FD0FA 0%, #2196F3 40%, #1259B0 100%);
      box-shadow: 0 18px 40px rgba(21,101,192,.28);
      /* Ala del logo como sello de la marca */
      &::before { content: ''; position: absolute; right: -26px; top: -18px; width: 190px; height: 170px;
        background: url('/brand/wing.png') no-repeat center / contain; opacity: .95; transform: rotate(-8deg);
        filter: drop-shadow(0 10px 18px rgba(0,0,0,.18)); }
      /* Franja de colores de "CHICHARRÓN" */
      &::after { content: ''; position: absolute; left: 0; right: 0; bottom: 0; height: 6px; background: var(--rainbow); }
      h1 { position: relative; font-family: var(--font-display); font-size: 32px; font-weight: 600; line-height: 1.1; margin: 2px 0 8px; max-width: 70%; }
      .hero-date, .hero-line { position: relative; }
    }
    @media (max-width: 600px) { .hero::before { width: 120px; height: 108px; right: -22px; top: -10px; opacity: .9; } .hero h1 { max-width: 78%; } }
    .hero-date { font-size: 14px; opacity: .85; }
    .hero-line { font-size: 16px; line-height: 1.45; max-width: 560px; opacity: .95; }
    .hero-stats { display: grid; grid-template-columns: repeat(3, 1fr); gap: 10px; margin-top: 18px; position: relative; z-index: 1;
      div { background: rgba(255,255,255,.14); border: 1px solid rgba(255,255,255,.18); border-radius: 16px;
        padding: 10px 12px; display: flex; flex-direction: column; }
      strong { font-family: var(--font-display); font-size: 26px; line-height: 1.05; }
      span { font-size: 13px; opacity: .9; } }

    .notice { display: flex; align-items: center; gap: 12px; padding: 16px; border-radius: 18px;
      text-decoration: none !important;
      div { flex: 1; } strong { display: block; font-size: 16px; } p { font-size: 14px; margin-top: 2px; }
      &.bad { background: #FDE4E2; color: var(--color-error); p { color: var(--color-text-primary); } } }
    .btn-pill { border: none; border-radius: 999px; padding: 10px 16px; font-weight: 600; cursor: pointer; }

    /* ── Encabezados de sección ── */
    .section-head { display: flex; align-items: baseline; gap: 10px; margin-bottom: 12px;
      h2 { font-family: var(--font-display); font-size: 21px; color: var(--color-brown); }
      .muted { margin-left: auto; } }
    .badge-count { background: var(--color-error); color: #fff; border-radius: 999px; padding: 2px 10px;
      font-size: 13px; font-weight: 700; align-self: center; }

    /* ── Pendientes ── */
    .all-good { display: flex; align-items: center; gap: 14px; padding: 18px; border-radius: 20px;
      background: var(--color-forest-light); color: var(--color-forest);
      strong { font-size: 16px; } p { color: var(--color-text-secondary); font-size: 14px; margin-top: 2px; } }
    .check { width: 44px; height: 44px; border-radius: 50%; display: grid; place-items: center; flex-shrink: 0;
      background: var(--color-forest); color: #fff; }

    .task { background: var(--color-bg-card); border: 1px solid var(--color-border); border-radius: 22px;
      padding: 16px; margin-bottom: 12px; box-shadow: 0 1px 2px rgba(16,24,40,.04), 0 10px 26px rgba(16,24,40,.06); }
    .task-kind { display: flex; align-items: center; gap: 6px; font-size: 12px; font-weight: 700;
      text-transform: uppercase; letter-spacing: .04em; margin-bottom: 10px;
      &.red { color: var(--color-error); } &.amber { color: var(--color-warning); } }
    .task-who { display: flex; align-items: center; gap: 12px;
      div { flex: 1; min-width: 0; display: flex; flex-direction: column; }
      strong { font-size: 17px; color: var(--color-brown); }
      .sub { font-size: 13px; color: var(--color-text-secondary); } }
    .amount { font-family: var(--font-display); font-size: 20px; font-weight: 700; color: var(--color-brown); }
    .avatar { width: 44px; height: 44px; border-radius: 50%; flex-shrink: 0; display: grid; place-items: center;
      font-weight: 700; font-size: 17px; background: var(--color-primary-light); color: var(--color-primary-dark);
      &.amber { background: var(--color-accent-light); color: var(--color-warning); } }
    .bubble { margin: 12px 0 0; padding: 10px 14px; border-radius: 4px 16px 16px 16px; background: var(--color-bg-input);
      font-size: 15px; color: var(--color-text-primary); line-height: 1.4; }

    .btn-big { width: 100%; margin-top: 14px; min-height: 50px; border-radius: 14px; border: none; cursor: pointer;
      display: inline-flex; align-items: center; justify-content: center; gap: 8px;
      font-family: inherit; font-size: 16px; font-weight: 700; text-decoration: none !important;
      &.primary { background: var(--color-primary); color: #fff; box-shadow: 0 8px 18px rgba(30,136,229,.25); }
      &.green { background: var(--color-forest); color: #fff; }
      &.red { background: var(--color-error); color: #fff; }
      &.ghost { background: var(--color-bg-input); color: var(--color-text-primary); }
      &:disabled { opacity: .5; cursor: default; } }

    /* ── Agenda ── */
    .empty { display: flex; flex-direction: column; align-items: center; gap: 6px; text-align: center;
      padding: 32px 20px; border-radius: 22px; background: var(--color-bg-card); border: 1px dashed var(--color-border);
      color: var(--color-text-muted); strong { font-size: 17px; color: var(--color-brown); }
      p { color: var(--color-text-secondary); } .link { font-weight: 600; margin-top: 6px; } }
    .hour { margin-bottom: 16px; }
    .hour-head { display: flex; align-items: center; gap: 10px; margin-bottom: 10px; }
    .hour-time { font-family: var(--font-display); font-size: 19px; font-weight: 700; color: var(--color-brown); white-space: nowrap; }
    .hour-line { flex: 1; height: 1px; background: var(--color-border); }
    .hour-people { font-size: 13px; color: var(--color-text-secondary); white-space: nowrap; }
    .res { background: var(--color-bg-card); border: 1px solid var(--color-border); border-radius: 20px; padding: 14px 16px;
      margin-bottom: 10px; box-shadow: 0 1px 2px rgba(16,24,40,.04);
      &.vip { border-color: #FFD48A; background: linear-gradient(180deg, #FFF8EC, #fff 70%); } }
    .res-top { display: flex; align-items: flex-start; justify-content: space-between; gap: 10px; }
    .res-name { min-width: 0; display: flex; flex-direction: column;
      strong { font-size: 17px; color: var(--color-brown); }
      .res-sub { font-size: 14px; color: var(--color-text-secondary); margin-top: 2px; } }
    .state { display: inline-flex; align-items: center; gap: 6px; padding: 5px 10px; border-radius: 999px;
      font-size: 13px; font-weight: 700; white-space: nowrap;
      i { width: 8px; height: 8px; border-radius: 50%; background: currentColor; }
      &.ok { background: var(--color-forest-light); color: var(--color-forest); }
      &.wait { background: var(--color-accent-light); color: #B45F06; }
      &.pay { background: #E3F2FD; color: var(--color-info); } }
    .res-tags { margin-top: 8px; }
    .tag-vip { display: inline-flex; align-items: center; gap: 4px; font-size: 13px; font-weight: 700; color: #B45F06; }
    .res-actions { display: flex; align-items: center; gap: 8px; margin-top: 12px; flex-wrap: wrap; }
    .btn-small { display: inline-flex; align-items: center; gap: 6px; min-height: 40px; padding: 0 14px; border-radius: 12px;
      border: 1px solid var(--color-border); background: var(--color-bg-card); color: var(--color-forest);
      font-family: inherit; font-size: 14px; font-weight: 600; cursor: pointer; text-decoration: none !important;
      &.green { background: var(--color-forest); border-color: var(--color-forest); color: #fff; }
      &.blue { background: #E3F2FD; border-color: #BBDEFB; color: var(--color-info); }
      &:disabled { opacity: .5; } }
    .res-num { margin-left: auto; font-size: 13px; color: var(--color-text-muted); }

    /* ── Reseñas ── */
    .rating-card { display: flex; align-items: center; gap: 16px; padding: 16px; border-radius: 20px; margin-bottom: 12px;
      background: var(--color-bg-card); border: 1px solid var(--color-border); }
    .rating-big { font-family: var(--font-display); font-size: 44px; font-weight: 700; color: var(--color-brown); line-height: 1; }
    .stars { color: #E6DCCF; letter-spacing: 1px; .on { color: var(--color-accent); } &.big { font-size: 22px; } }
    .review { padding: 14px 16px; border-radius: 18px; margin-bottom: 10px; background: var(--color-bg-card);
      border: 1px solid var(--color-border);
      &.low { border-left: 5px solid var(--color-error); }
      p { font-size: 15px; color: var(--color-text-primary); margin-top: 6px; line-height: 1.45; }
      .hint { font-size: 13px; color: var(--color-text-secondary); } }
    .review-top { display: flex; justify-content: space-between; gap: 8px; strong { color: var(--color-brown); } }

    /* ── Hojas ── */
    .sheet-bg { position: fixed; inset: 0; z-index: 1000; background: rgba(16,24,40,.55);
      display: flex; align-items: flex-end; justify-content: center; animation: fade .15s ease; }
    .sheet { width: 100%; max-width: 520px; max-height: 92vh; overflow: auto; background: var(--color-bg-card);
      border-radius: 26px 26px 0 0; padding: 10px 20px calc(20px + var(--safe-bottom));
      animation: up .2s ease;
      h3 { font-family: var(--font-display); font-size: 22px; color: var(--color-brown); }
      .sheet-sub { color: var(--color-text-secondary); font-size: 15px; margin-top: 4px; line-height: 1.45; } }
    @media (min-width: 768px) { .sheet-bg { align-items: center; } .sheet { border-radius: 26px; padding-bottom: 22px; } }
    .sheet-handle { display: block; width: 44px; height: 5px; border-radius: 999px; background: var(--color-border); margin: 0 auto 14px; }
    .receipt-box { margin: 14px 0; min-height: 120px; display: grid; place-items: center; border-radius: 16px;
      background: var(--color-bg-input); overflow: hidden;
      img { width: 100%; max-height: 52vh; object-fit: contain; } }
    .question { font-size: 16px; font-weight: 600; color: var(--color-brown); }
    .sheet-actions { display: grid; grid-template-columns: 1fr 1.4fr; gap: 10px; }
    .reasons { display: flex; flex-direction: column; gap: 8px; margin: 14px 0 10px; }
    .reason { text-align: left; padding: 14px; border-radius: 14px; border: 1.5px solid var(--color-border);
      background: var(--color-bg-card); font-family: inherit; font-size: 15px; cursor: pointer; color: var(--color-text-primary);
      &.on { border-color: var(--color-error); background: #FDECEA; color: var(--color-error); font-weight: 600; } }
    .note { width: 100%; padding: 12px 14px; border-radius: 14px; border: 1.5px solid var(--color-border);
      font-family: inherit; font-size: 15px; resize: none; background: var(--color-bg-card); }
    @keyframes fade { from { opacity: 0; } to { opacity: 1; } }
    @keyframes up { from { transform: translateY(30px); opacity: .6; } to { transform: none; opacity: 1; } }

    .toast { position: fixed; left: 50%; transform: translateX(-50%); z-index: 1100;
      bottom: calc(var(--bottom-nav-height) + var(--safe-bottom) + 14px);
      display: inline-flex; align-items: center; gap: 8px; max-width: 92vw;
      background: var(--color-forest); color: #fff; padding: 12px 18px; border-radius: 999px;
      font-size: 15px; font-weight: 600; box-shadow: var(--shadow-lg);
      &.error { background: var(--color-error); } }
    @media (min-width: 768px) { .toast { bottom: 28px; } }

    @media (max-width: 600px) {
      .hero { padding: 20px 18px 16px; border-radius: 22px; h1 { font-size: 26px; } }
      .hero-stats strong { font-size: 22px; }
    }
  `]
})
export class TodayComponent implements OnInit, OnDestroy {
  data: TodaySummary | null = null;
  loading = false;
  error = false;
  groups: { label: string; people: number; items: Reservation[] }[] = [];
  waStatus: SessionStatus | null = null;
  busy: Record<string, boolean> = {};
  firstName = '';

  sheet: SheetKind = null;
  target: Reservation | null = null;
  receiptUrl: SafeUrl | null = null;
  receiptIsImage = true;
  receiptError = false;
  private rawReceiptUrl: string | null = null;

  rejectNote = '';
  readonly rejectReasons = [
    'No vemos el dinero en la cuenta',
    'El comprobante no se ve claro',
    'El valor no coincide con la reserva',
    'Es el comprobante de otro pago',
  ];

  toast = '';
  toastError = false;
  private toastTimer: any;

  private subs = new Subscription();
  private refresh$ = new Subject<void>();

  constructor(private api: ApiService, private ws: WebSocketService, private auth: AuthService,
              private sanitizer: DomSanitizer) {
    const first = (this.auth.getCurrentUser()?.fullName || '').trim().split(/\s+/)[0] || '';
    // La cuenta por defecto se llama "Administrador": en ese caso saludamos sin nombre
    this.firstName = /^admin/i.test(first) ? '' : first;
  }

  ngOnInit(): void {
    this.load();
    // Un mensaje nuevo o un chat que cambia → refrescar (agrupado para no pedir muchas veces seguidas)
    this.subs.add(merge(this.ws.onNewMessage(), this.ws.onConversationUpdate(), this.refresh$)
      .pipe(debounceTime(2500))
      .subscribe(() => this.load(true)));
    this.subs.add(this.ws.onSessionStatus().subscribe(ev => this.waStatus = (ev as any)?.status ?? this.waStatus));
  }

  ngOnDestroy(): void {
    this.subs.unsubscribe();
    this.revokeReceipt();
    clearTimeout(this.toastTimer);
  }

  load(silent = false): void {
    if (!silent) this.loading = true;
    this.api.getToday().subscribe({
      next: r => {
        this.data = r.data;
        this.groups = this.groupByHour(r.data?.reservations ?? []);
        this.loading = false;
        this.error = false;
      },
      error: () => { this.loading = false; this.error = true; }
    });
    this.api.getSessionStatus().subscribe({
      next: r => this.waStatus = r.data?.status ?? null,
      error: () => this.waStatus = null
    });
  }

  // ── Acciones ────────────────────────────────────────────────────────────

  openReceipt(r: Reservation): void {
    this.target = r;
    this.sheet = 'receipt';
    this.receiptError = false;
    this.revokeReceipt();
    this.api.getReceipts(r.id).subscribe({
      next: res => {
        const last = (res.data || [])[0];
        if (!last) { this.receiptError = true; return; }
        this.api.getReceiptFile(r.id, last.id).subscribe({
          next: blob => {
            this.rawReceiptUrl = URL.createObjectURL(blob);
            this.receiptUrl = this.sanitizer.bypassSecurityTrustUrl(this.rawReceiptUrl);
            this.receiptIsImage = (last.mimeType || blob.type || '').startsWith('image/');
          },
          error: () => this.receiptError = true
        });
      },
      error: () => this.receiptError = true
    });
  }

  askMarkPaid(r: Reservation): void {
    this.target = r;
    this.sheet = 'markPaid';
  }

  approve(r: Reservation): void {
    this.busy[r.id] = true;
    this.api.confirmReservation(r.id).subscribe({
      next: () => {
        this.busy[r.id] = false;
        this.closeSheet();
        this.show(`Listo. La reserva de ${r.customerName} quedó confirmada y le avisamos.`);
        this.load(true);
      },
      error: e => { this.busy[r.id] = false; this.show(this.errorText(e), true); }
    });
  }

  reject(r: Reservation): void {
    const note = this.rejectNote.trim();
    if (!note) return;
    this.busy[r.id] = true;
    this.api.rejectReceipt(r.id, note).subscribe({
      next: () => {
        this.busy[r.id] = false;
        this.closeSheet();
        this.show(`Le pedimos a ${r.customerName} un nuevo comprobante.`);
        this.load(true);
      },
      error: e => { this.busy[r.id] = false; this.show(this.errorText(e), true); }
    });
  }

  closeSheet(): void {
    this.sheet = null;
    this.target = null;
    this.rejectNote = '';
    this.revokeReceipt();
  }

  private revokeReceipt(): void {
    if (this.rawReceiptUrl) URL.revokeObjectURL(this.rawReceiptUrl);
    this.rawReceiptUrl = null;
    this.receiptUrl = null;
  }

  private show(text: string, isError = false): void {
    this.toast = text;
    this.toastError = isError;
    clearTimeout(this.toastTimer);
    this.toastTimer = setTimeout(() => this.toast = '', 4000);
  }

  private errorText(e: any): string {
    return e?.error?.message || 'No se pudo completar. Intenta de nuevo.';
  }

  // ── Textos ──────────────────────────────────────────────────────────────

  get pendingCount(): number {
    return (this.data?.waitingChats.length ?? 0) + (this.data?.receiptsToReview.length ?? 0);
  }

  get roundAvg(): number {
    return Math.round(this.data?.averageRating ?? 0);
  }

  get greeting(): string {
    const h = new Date().getHours();
    return h < 12 ? 'Buenos días' : h < 19 ? 'Buenas tardes' : 'Buenas noches';
  }

  get dateLabel(): string {
    const d = this.data?.date ? new Date(this.data.date + 'T00:00:00') : new Date();
    const s = d.toLocaleDateString('es-CO', { weekday: 'long', day: 'numeric', month: 'long' });
    return s.charAt(0).toUpperCase() + s.slice(1);
  }

  /** El día en una frase: lo primero que se lee. */
  get summaryLine(): string {
    const d = this.data;
    if (!d) return '';
    const n = d.reservations.length;
    const today = n === 0
      ? 'Hoy no hay reservas.'
      : `Hoy tienes ${n} ${n === 1 ? 'reserva' : 'reservas'} para ${d.people} ${d.people === 1 ? 'persona' : 'personas'}.`;
    const pending = this.pendingCount;
    const tail = pending > 0
      ? ` Hay ${pending} ${pending === 1 ? 'cosa' : 'cosas'} esperando por ti.`
      : ' Todo está al día.';
    return today + tail;
  }

  private groupByHour(list: Reservation[]) {
    const map = new Map<string, Reservation[]>();
    [...list].sort((a, b) => (a.time || '').localeCompare(b.time || ''))
      .forEach(r => {
        const key = r.time ? r.time.substring(0, 5) : '—';
        map.set(key, [...(map.get(key) || []), r]);
      });
    return [...map.entries()].map(([key, items]) => ({
      label: key === '—' ? 'Sin hora' : this.fmtTime(key),
      people: items.reduce((s, r) => s + (r.partySize || 0), 0),
      items
    }));
  }

  initial(name: string): string {
    return (name || '?').trim().charAt(0).toUpperCase();
  }

  fmtTime(t: string | null | undefined): string {
    if (!t) return '';
    const [h, m] = t.split(':').map(Number);
    const h12 = h % 12 === 0 ? 12 : h % 12;
    return `${h12}:${String(m).padStart(2, '0')} ${h < 12 ? 'a. m.' : 'p. m.'}`;
  }

  fmtDate(d: string | null | undefined): string {
    if (!d) return '';
    return new Date(d + 'T00:00:00').toLocaleDateString('es-CO', { weekday: 'long', day: 'numeric', month: 'short' });
  }

  money(v: number | null | undefined): string {
    return v ? '$' + Math.round(v).toLocaleString('es-CO') : 'Sin costo';
  }

  ago(iso: string | null): string {
    if (!iso) return 'un momento';
    const min = Math.max(0, Math.round((Date.now() - new Date(iso).getTime()) / 60000));
    if (min < 1) return 'un momento';
    if (min < 60) return `${min} min`;
    const h = Math.floor(min / 60);
    return h < 24 ? `${h} ${h === 1 ? 'hora' : 'horas'}` : `${Math.floor(h / 24)} días`;
  }

  /** WhatsApp solo para celulares colombianos reales (no para números ocultos de WhatsApp). */
  waLink(phone: string | null | undefined): string | null {
    const d = (phone || '').replace(/\D/g, '');
    const local = d.length === 12 && d.startsWith('57') ? d.substring(2) : d;
    return local.length === 10 && local.startsWith('3') ? `https://wa.me/57${local}` : null;
  }

  isCelebration(c: CelebrationType | null | undefined): boolean {
    return !!c && c !== 'NONE';
  }

  celebrationLabel(c: CelebrationType | null | undefined): string {
    switch (c) {
      case 'BIRTHDAY': case 'BIRTHDAY_MALE': case 'BIRTHDAY_FEMALE': return 'Cumpleaños 🎂';
      case 'ANNIVERSARY': return 'Aniversario';
      case 'GRADUATION': return 'Grado';
      case 'FIRST_COMMUNION': return 'Primera comunión';
      default: return '';
    }
  }

  /** Estados en palabras de todos los días. */
  stateLabel(r: Reservation): string {
    switch (r.status as ReservationStatus) {
      case 'CONFIRMED': return r.totalPrice > 0 ? 'Pagada' : 'Confirmada';
      case 'PAYMENT_RECEIPT_SENT': return 'Revisar pago';
      default: return 'Falta pagar';
    }
  }

  stateClass(r: Reservation): string {
    return r.status === 'CONFIRMED' ? 'ok' : r.status === 'PAYMENT_RECEIPT_SENT' ? 'pay' : 'wait';
  }
}

import { Component, OnInit, OnDestroy } from '@angular/core';
import { Subscription } from 'rxjs';
import { ApiService } from '../../core/services/api.service';
import { WebSocketService } from '../../core/services/websocket.service';

@Component({
  selector: 'app-dashboard-home',
  template: `
    <div class="ui-page stats-page">
      <header class="ui-head">
        <div class="ui-head-text">
          <h1>Cómo va el bot</h1>
          <p>Lo que pasó hoy, {{ today }}. Se actualiza solo.</p>
        </div>
        <button class="ui-btn line" (click)="loadMetrics()"><app-icon name="refresh" [size]="18"></app-icon> Actualizar</button>
      </header>

      <div class="loading" *ngIf="loading"><div class="spinner"></div></div>

      <ng-container *ngIf="!loading && d">
        <section class="card hero">
          <div class="ring" [style.--p]="autoPct">
            <strong>{{ autoPct }}%</strong>
          </div>
          <div>
            <h2>{{ d.totalMessagesIn | number }} {{ d.totalMessagesIn === 1 ? 'mensaje' : 'mensajes' }} de clientes hoy</h2>
            <p>{{ d.totalMessagesIn ? 'El bot resolvió solo el ' + autoPct + '%. ' : '' }}{{ d.totalHumanTakeovers
              ? d.totalHumanTakeovers + (d.totalHumanTakeovers === 1 ? ' cliente pidió' : ' clientes pidieron') + ' hablar con una persona.'
              : 'Nadie tuvo que pasar a una persona.' }}</p>
          </div>
        </section>

        <h2 class="ui-section-title">¿Cómo respondió?</h2>
        <section class="card bars">
          <div class="bar-row" *ngFor="let b of bars">
            <div class="bar-label"><span class="dot" [style.background]="b.color"></span>{{ b.label }}<b>{{ b.value | number }}</b></div>
            <div class="bar"><div [style.width.%]="b.pct" [style.background]="b.color"></div></div>
            <small>{{ b.help }}</small>
          </div>
        </section>

        <h2 class="ui-section-title">Más datos</h2>
        <div class="tiles">
          <div class="tile"><strong>{{ d.newContacts | number }}</strong><span>Clientes nuevos hoy</span></div>
          <div class="tile"><strong>{{ d.activeConversations | number }}</strong><span>Chats abiertos</span></div>
          <div class="tile"><strong>{{ d.totalMessagesOut | number }}</strong><span>Mensajes enviados</span></div>
          <div class="tile"><strong>{{ reservations.total | number }}</strong><span>Reservas en total</span></div>
          <div class="tile"><strong>{{ reservations.pending | number }}</strong><span>Reservas sin pagar</span></div>
          <div class="tile"><strong>{{ reservations.confirmed | number }}</strong><span>Reservas confirmadas</span></div>
        </div>

        <ng-container *ngIf="recentEvents.length">
          <h2 class="ui-section-title">Ahora mismo</h2>
          <section class="card feed">
            <div class="ev" *ngFor="let ev of recentEvents">
              <app-icon [name]="ev.in ? 'chat' : 'bot'" [size]="18"></app-icon>
              <span>{{ ev.text }}</span><small>{{ ev.time }}</small>
            </div>
          </section>
        </ng-container>
      </ng-container>
    </div>
  `,
  styles: [`
    .stats-page { max-width: 980px; }
    .loading { display: flex; justify-content: center; padding: 48px; }
    .hero { display: flex; align-items: center; gap: 22px; flex-wrap: wrap;
      h2 { font-family: var(--font-display); font-size: 24px; color: var(--color-brown); line-height: 1.2; }
      p { color: var(--color-text-secondary); margin-top: 6px; line-height: 1.45; } }
    .ring { --p: 0; width: 118px; height: 118px; border-radius: 50%; flex-shrink: 0; display: grid; place-items: center;
      background: conic-gradient(var(--color-forest) calc(var(--p) * 1%), var(--color-bg-input) 0);
      position: relative;
      &::before { content: ''; position: absolute; inset: 12px; border-radius: 50%; background: #fff; }
      strong { position: relative; font-family: var(--font-display); font-size: 28px; color: var(--color-forest); } }
    .bars { display: flex; flex-direction: column; gap: 18px; }
    .bar-label { display: flex; align-items: center; gap: 8px; font-size: 15px; font-weight: 600; color: var(--color-brown);
      b { margin-left: auto; font-size: 17px; } }
    .dot { width: 10px; height: 10px; border-radius: 50%; }
    .bar { height: 12px; border-radius: 6px; background: var(--color-bg-input); overflow: hidden; margin: 8px 0 4px;
      div { height: 100%; border-radius: 6px; transition: width .6s ease; } }
    small { color: var(--color-text-muted); font-size: 13px; }
    .tiles { display: grid; grid-template-columns: repeat(3, 1fr); gap: 12px;
      @media (max-width: 600px) { grid-template-columns: repeat(2, 1fr); } }
    .tile { display: flex; flex-direction: column; padding: 14px 16px; border-radius: 18px; background: var(--color-bg-card); border: 1px solid var(--color-border);
      strong { font-family: var(--font-display); font-size: 26px; color: var(--color-brown); }
      span { font-size: 14px; color: var(--color-text-secondary); } }
    .feed { display: flex; flex-direction: column; gap: 8px; padding: 14px 16px; margin-bottom: 20px; }
    .ev { display: flex; align-items: center; gap: 10px; font-size: 15px; color: var(--color-text-primary);
      app-icon { color: var(--color-primary-dark); } span { flex: 1; } small { white-space: nowrap; } }
  `]
})
export class DashboardHomeComponent implements OnInit, OnDestroy {
  loading = true;
  today = new Date().toLocaleDateString('es-CO', { weekday: 'long', day: 'numeric', month: 'long' });
  d: {
    totalMessagesIn: number; totalMessagesOut: number; totalAiCalls: number; totalFaqMatches: number;
    totalKeywordMatches: number; totalHumanTakeovers: number; newContacts: number; activeConversations: number;
  } | null = null;
  reservations = { total: 0, pending: 0, confirmed: 0 };
  bars: { label: string; value: number; pct: number; color: string; help: string }[] = [];
  autoPct = 0;
  recentEvents: { in: boolean; text: string; time: string }[] = [];

  private subs = new Subscription();

  constructor(private api: ApiService, private ws: WebSocketService) {}

  ngOnInit(): void {
    this.loadMetrics();
    this.subs.add(this.ws.onNewMessage().subscribe(ev => {
      const inbound = ev.direction === 'INBOUND';
      const who = ev.displayName || ev.phone;
      this.recentEvents.unshift({
        in: inbound,
        text: inbound ? `Escribió ${who}` : `${ev.processedBy === 'HUMAN' ? 'Tú le respondiste' : 'El bot le respondió'} a ${who}`,
        time: new Date(ev.sentAt).toLocaleTimeString('es-CO', { hour: 'numeric', minute: '2-digit' })
      });
      if (this.recentEvents.length > 8) this.recentEvents.pop();
    }));
  }

  loadMetrics(): void {
    this.loading = true;
    this.api.getMetricsSummary().subscribe({
      next: r => {
        const m: any = r.data?.metrics || {};
        const d = {
          totalMessagesIn: m.totalMessagesIn || 0, totalMessagesOut: m.totalMessagesOut || 0,
          totalAiCalls: m.totalAiCalls || 0, totalFaqMatches: m.totalFaqMatches || 0,
          totalKeywordMatches: m.totalKeywordMatches || 0, totalHumanTakeovers: m.totalHumanTakeovers || 0,
          newContacts: m.newContacts || 0, activeConversations: m.activeConversations || 0
        };
        this.d = d;
        this.reservations = {
          total: r.data?.totalReservations || 0,
          pending: r.data?.pendingReservations || 0,
          confirmed: r.data?.confirmedReservations || 0
        };
        const saved = d.totalFaqMatches + d.totalKeywordMatches;
        const base = Math.max(d.totalMessagesIn, saved + d.totalAiCalls + d.totalHumanTakeovers, 1);
        const pct = (v: number) => Math.min(100, Math.round(v * 100 / base));
        this.autoPct = d.totalMessagesIn ? Math.min(100, Math.round((d.totalMessagesIn - d.totalHumanTakeovers) * 100 / d.totalMessagesIn)) : 0;
        this.bars = [
          { label: 'Con respuestas guardadas', value: saved, pct: pct(saved), color: 'var(--color-forest)',
            help: 'Preguntas que están en "Respuestas del bot" (horarios, precios…).' },
          { label: 'Con inteligencia artificial', value: d.totalAiCalls, pct: pct(d.totalAiCalls), color: 'var(--color-accent)',
            help: 'Preguntas que no estaban guardadas. Si se repiten, conviene agregarlas.' },
          { label: 'Pasados a ti', value: d.totalHumanTakeovers, pct: pct(d.totalHumanTakeovers), color: 'var(--color-primary)',
            help: 'Clientes que pidieron hablar con una persona.' },
        ];
        this.loading = false;
      },
      error: () => { this.loading = false; }
    });
  }

  ngOnDestroy(): void { this.subs.unsubscribe(); }
}

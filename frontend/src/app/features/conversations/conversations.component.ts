import { Component, OnInit, OnDestroy } from '@angular/core';
import { Router } from '@angular/router';
import { Subject, Subscription, debounceTime, merge } from 'rxjs';
import { ApiService } from '../../core/services/api.service';
import { WebSocketService } from '../../core/services/websocket.service';
import { Conversation } from '../../core/models/models';

type Filter = '' | 'HUMAN_TAKEOVER' | 'AUTO' | 'CLOSED';

/**
 * Lista de chats, estilo WhatsApp. Arriba siempre los clientes que esperan a una persona;
 * cada fila dice en palabras quién está respondiendo (el bot o tú).
 */
@Component({
  selector: 'app-conversations',
  template: `
    <div class="ui-page chats">
      <header class="ui-head">
        <div class="ui-head-text">
          <h1>Chats</h1>
          <p>Lo que escriben los clientes por WhatsApp. El bot responde solo; tú entras cuando alguien pide hablar con una persona.</p>
        </div>
      </header>

      <label class="ui-search">
        <app-icon name="search" [size]="20"></app-icon>
        <input type="search" [(ngModel)]="search" (ngModelChange)="search$.next()" placeholder="Buscar por nombre o teléfono">
      </label>

      <div class="ui-seg tabs">
        <button [class.on]="filter === ''" (click)="setFilter('')">Todos</button>
        <button [class.on]="filter === 'HUMAN_TAKEOVER'" (click)="setFilter('HUMAN_TAKEOVER')">
          Te esperan <span class="n" *ngIf="waitingCount">{{ waitingCount }}</span>
        </button>
        <button [class.on]="filter === 'AUTO'" (click)="setFilter('AUTO')">Bot</button>
        <button [class.on]="filter === 'CLOSED'" (click)="setFilter('CLOSED')">Cerrados</button>
      </div>

      <div class="loading" *ngIf="loading && !loaded"><div class="spinner"></div></div>

      <ng-container *ngIf="loaded">
        <div class="ui-empty" *ngIf="!conversations.length">
          <app-icon name="chat" [size]="32"></app-icon>
          <strong>{{ emptyTitle }}</strong>
          <p>{{ emptyText }}</p>
        </div>

        <ng-container *ngIf="filter === '' && waiting.length">
          <h2 class="ui-section-title red">
            <app-icon name="alert" [size]="18"></app-icon> Te están esperando
          </h2>
          <div class="list">
            <ng-container *ngFor="let c of waiting; trackBy: trackById">
              <ng-container *ngTemplateOutlet="row; context: { $implicit: c }"></ng-container>
            </ng-container>
          </div>
          <h2 class="ui-section-title" *ngIf="others.length">Los demás chats</h2>
        </ng-container>

        <div class="list" *ngIf="visibleList.length">
          <ng-container *ngFor="let c of visibleList; trackBy: trackById">
            <ng-container *ngTemplateOutlet="row; context: { $implicit: c }"></ng-container>
          </ng-container>
        </div>
      </ng-container>
    </div>

    <ng-template #row let-c>
      <a class="row" [routerLink]="['/conversations', c.id]" [class.waiting]="c.status === 'HUMAN_TAKEOVER'"
         [class.unread]="c.unreadCount > 0">
        <span class="ui-avatar" [class.green]="c.status === 'AUTO'">{{ initial(c) }}</span>
        <span class="body">
          <span class="top">
            <strong class="name">{{ name(c) }}</strong>
            <span class="time">{{ when(c.lastMessageAt) }}</span>
          </span>
          <span class="preview">
            <b *ngIf="c.lastMessageDirection === 'OUTBOUND'">{{ c.lastMessageBy === 'HUMAN' ? 'Tú:' : 'Bot:' }}</b>
            {{ c.lastMessagePreview || (c.contact?.phone ? 'Sin mensajes' : '') }}
          </span>
          <span class="meta">
            <span class="ui-pill bad" *ngIf="c.status === 'HUMAN_TAKEOVER'"><i></i>Te espera{{ c.handoffNumber ? ' · Chat #' + c.handoffNumber : '' }}</span>
            <span class="who" *ngIf="c.status === 'AUTO'"><app-icon name="bot" [size]="15"></app-icon> Lo atiende el bot</span>
            <span class="who" *ngIf="c.status === 'CLOSED' || c.status === 'WAITING'">Cerrado</span>
          </span>
        </span>
        <span class="badge-n" *ngIf="c.unreadCount > 0">{{ c.unreadCount }}</span>
        <app-icon class="chev" name="chevron" [size]="20"></app-icon>
      </a>
    </ng-template>
  `,
  styles: [`
    .chats { max-width: 860px; }
    .ui-search { margin-bottom: 12px; }
    .tabs { margin-bottom: 16px; }
    .loading { display: flex; justify-content: center; padding: 48px 0; }
    .ui-section-title { display: flex; align-items: center; gap: 8px; margin-top: 8px;
      &.red { color: var(--color-error); } }

    .list { background: var(--color-bg-card); border: 1px solid var(--color-border); border-radius: 22px; overflow: hidden;
      box-shadow: 0 1px 2px rgba(16,24,40,.04), 0 8px 24px rgba(16,24,40,.05); margin-bottom: 8px; }
    .row { display: flex; align-items: center; gap: 14px; padding: 14px 16px; text-decoration: none !important;
      color: inherit; border-bottom: 1px solid var(--color-border); transition: background .15s;
      &:last-child { border-bottom: none; }
      &:hover { background: #F5F9FD; }
      &.waiting { background: #FFF5F4; }
      &.unread .name { font-weight: 800; } }
    .body { flex: 1; min-width: 0; display: flex; flex-direction: column; gap: 3px; }
    .top { display: flex; align-items: baseline; gap: 10px; }
    .name { flex: 1; min-width: 0; font-size: 17px; font-weight: 700; color: var(--color-brown);
      overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
    .time { font-size: 13px; color: var(--color-text-muted); white-space: nowrap; }
    .preview { font-size: 15px; color: var(--color-text-secondary); overflow: hidden; text-overflow: ellipsis; white-space: nowrap;
      b { font-weight: 600; color: var(--color-text-muted); } }
    .meta { margin-top: 3px; }
    .meta .ui-pill { font-size: 12px; padding: 3px 10px; }
    .who { display: inline-flex; align-items: center; gap: 5px; font-size: 13px; color: var(--color-text-muted); }
    .badge-n { min-width: 26px; height: 26px; padding: 0 8px; border-radius: 999px; background: var(--color-primary); color: #fff;
      font-size: 13px; font-weight: 700; display: grid; place-items: center; }
    .chev { color: var(--color-text-muted); flex-shrink: 0; }
    @media (max-width: 600px) {
      .row { padding: 12px 14px; gap: 12px; }
      .chev { display: none; }
    }
  `]
})
export class ConversationsComponent implements OnInit, OnDestroy {
  conversations: Conversation[] = [];
  waiting: Conversation[] = [];
  others: Conversation[] = [];
  waitingCount = 0;
  search = '';
  filter: Filter = '';
  loading = false;
  loaded = false;
  readonly search$ = new Subject<void>();
  private subs = new Subscription();

  constructor(private api: ApiService, private ws: WebSocketService, private router: Router) {}

  ngOnInit(): void {
    this.load();
    this.subs.add(this.search$.pipe(debounceTime(300)).subscribe(() => this.load()));
    this.subs.add(merge(this.ws.onConversationUpdate(), this.ws.onNewMessage())
      .pipe(debounceTime(800)).subscribe(() => this.load()));
  }

  ngOnDestroy(): void { this.subs.unsubscribe(); }

  load(): void {
    this.loading = true;
    const q = this.search.trim() || undefined;
    this.api.getConversations(0, 100, q ? undefined : (this.filter || undefined), q).subscribe({
      next: r => {
        let list = r.data?.content || [];
        // La búsqueda ignora el estado en el servidor: aplicamos la pestaña aquí.
        if (q && this.filter) list = list.filter(c => c.status === this.filter);
        this.conversations = list;
        this.waiting = list.filter(c => c.status === 'HUMAN_TAKEOVER');
        this.others = list.filter(c => c.status !== 'HUMAN_TAKEOVER');
        if (!this.filter && !q) this.waitingCount = this.waiting.length;
        this.loading = false;
        this.loaded = true;
      },
      error: () => { this.loading = false; this.loaded = true; }
    });
    if (this.filter || q) {
      this.api.getConversations(0, 100, 'HUMAN_TAKEOVER').subscribe({
        next: r => this.waitingCount = r.data?.content?.length ?? 0,
        error: () => {}
      });
    }
  }

  /** En "Todos" los que esperan van en su propia sección arriba. */
  get visibleList(): Conversation[] {
    return this.filter === '' ? this.others : this.conversations;
  }

  setFilter(f: Filter): void {
    this.filter = f;
    this.load();
  }

  get emptyTitle(): string {
    if (this.search.trim()) return 'No encontré ese chat';
    switch (this.filter) {
      case 'HUMAN_TAKEOVER': return 'Nadie te está esperando';
      case 'AUTO': return 'No hay chats con el bot';
      case 'CLOSED': return 'No hay chats cerrados';
      default: return 'Todavía no hay chats';
    }
  }

  get emptyText(): string {
    if (this.search.trim()) return 'Revisa el nombre o escribe solo los últimos números del teléfono.';
    if (this.filter === 'HUMAN_TAKEOVER') return 'Cuando un cliente pida hablar con una persona, aparecerá aquí y te llegará al WhatsApp.';
    return 'Cuando un cliente escriba al WhatsApp del restaurante, aparecerá aquí.';
  }

  name(c: Conversation): string {
    return c.contact?.displayName || this.prettyPhone(c.contact?.phone) || 'Cliente';
  }

  initial(c: Conversation): string {
    return (this.name(c).replace(/[^A-Za-zÁÉÍÓÚÑáéíóúñ0-9]/g, '') || '?').charAt(0).toUpperCase();
  }

  /** "3:40 p. m." hoy, "Ayer", "sáb 12 dic". */
  when(iso?: string | null): string {
    if (!iso) return '';
    const d = new Date(iso);
    const today = new Date();
    const yesterday = new Date(); yesterday.setDate(today.getDate() - 1);
    if (d.toDateString() === today.toDateString()) {
      return d.toLocaleTimeString('es-CO', { hour: 'numeric', minute: '2-digit' });
    }
    if (d.toDateString() === yesterday.toDateString()) return 'Ayer';
    return d.toLocaleDateString('es-CO', { weekday: 'short', day: 'numeric', month: 'short' });
  }

  private prettyPhone(p?: string | null): string {
    const d = (p || '').replace(/\D/g, '');
    const local = d.length === 12 && d.startsWith('57') ? d.substring(2) : d;
    return local.length === 10 ? `${local.slice(0, 3)} ${local.slice(3, 6)} ${local.slice(6)}` : (p || '');
  }

  trackById(_: number, c: Conversation): string { return c.id; }
}

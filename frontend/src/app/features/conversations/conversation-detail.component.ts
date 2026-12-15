import { Component, OnInit, OnDestroy, AfterViewChecked, ElementRef, ViewChild } from '@angular/core';
import { ActivatedRoute, Router } from '@angular/router';
import { Subscription } from 'rxjs';
import { ApiService } from '../../core/services/api.service';
import { WebSocketService } from '../../core/services/websocket.service';
import { Message, Conversation } from '../../core/models/models';

/**
 * Un chat, como en WhatsApp. Arriba dice en palabras quién está respondiendo (el bot o tú)
 * con un solo botón para cambiarlo. Al escribir, el bot se pausa solo en este chat.
 */
@Component({
  selector: 'app-conversation-detail',
  template: `
    <div class="chat">
      <!-- Encabezado -->
      <header class="head">
        <span class="ui-avatar" [class.green]="conversation?.status === 'AUTO'">{{ initial() }}</span>
        <div class="who">
          <strong>{{ name() }}</strong>
          <span>{{ phoneLabel() }}</span>
        </div>
        <a *ngIf="waLink() as link" class="ui-btn line small hide-sm" [href]="link" target="_blank" rel="noopener">
          <app-icon name="whatsapp" [size]="18"></app-icon> Abrir en WhatsApp
        </a>
        <button class="icon-btn" (click)="sheet = 'delete'" title="Borrar chat" aria-label="Borrar chat">
          <app-icon name="trash" [size]="20"></app-icon>
        </button>
      </header>

      <!-- Quién responde -->
      <div class="mode" *ngIf="conversation" [class.human]="isHuman">
        <span class="mode-icon"><app-icon [name]="isHuman ? 'user' : 'bot'" [size]="20"></app-icon></span>
        <div class="mode-text">
          <strong>{{ isHuman ? 'Estás atendiendo tú' : 'El bot está respondiendo' }}
            <ng-container *ngIf="isHuman && conversation.handoffNumber"> · Chat #{{ conversation.handoffNumber }}</ng-container></strong>
          <span>{{ isHuman ? 'El bot está en pausa en este chat.' : 'Si escribes aquí, el bot se pausa en este chat.' }}</span>
        </div>
        <button *ngIf="isHuman" class="ui-btn small green" (click)="release()" [disabled]="busy">
          <app-icon name="bot" [size]="18"></app-icon> Devolver al bot
        </button>
        <button *ngIf="!isHuman" class="ui-btn small line" (click)="takeover()" [disabled]="busy">
          <app-icon name="user" [size]="18"></app-icon> Atender yo
        </button>
      </div>

      <!-- Mensajes -->
      <div class="messages" #messagesContainer>
        <div class="loading" *ngIf="loadingMessages"><div class="spinner"></div></div>

        <ng-container *ngFor="let msg of messages; let i = index; trackBy: trackById">
          <div class="day" *ngIf="showDate(i)"><span>{{ dayLabel(msg.sentAt) }}</span></div>
          <div class="msg" [class.out]="msg.direction === 'OUTBOUND'">
            <div class="bubble" [class.bot]="isBotMsg(msg)" [class.me]="msg.processedBy === 'HUMAN' && msg.direction === 'OUTBOUND'">
              <span class="author" *ngIf="msg.direction === 'OUTBOUND'">
                <app-icon [name]="msg.processedBy === 'HUMAN' ? 'user' : 'bot'" [size]="13"></app-icon>
                {{ msg.processedBy === 'HUMAN' ? 'Tú' : 'Bot' }}
              </span>
              <p>{{ text(msg) }}</p>
              <span class="time">{{ time(msg.sentAt) }}<span class="failed" *ngIf="msg.status === 'FAILED'"> · No se envió</span></span>
            </div>
          </div>
        </ng-container>

        <div class="ui-empty" *ngIf="!loadingMessages && messages.length === 0">
          <app-icon name="chat" [size]="30"></app-icon>
          <strong>Sin mensajes todavía</strong>
        </div>
        <div #scrollAnchor></div>
      </div>

      <!-- Escribir -->
      <div class="composer">
        <textarea #box [(ngModel)]="replyText" (input)="grow(box)" (keydown)="onKeydown($event)" rows="1"
                  [disabled]="sending" placeholder="Escribe tu respuesta…"></textarea>
        <button class="send" (click)="send()" [disabled]="!replyText.trim() || sending" aria-label="Enviar">
          <span *ngIf="sending" class="spinner white"></span>
          <app-icon *ngIf="!sending" name="send" [size]="22"></app-icon>
        </button>
      </div>
    </div>

    <!-- Confirmar borrado -->
    <div class="ui-sheet-bg" *ngIf="sheet === 'delete'" (click)="sheet = null">
      <div class="ui-sheet" (click)="$event.stopPropagation()">
        <span class="ui-sheet-handle"></span>
        <h3>¿Borrar este chat?</h3>
        <p class="ui-sheet-sub">Desaparece de la lista del panel. Al cliente no le llega nada y si vuelve a escribir, el chat aparece de nuevo.</p>
        <div class="ui-sheet-actions">
          <button class="ui-btn soft" (click)="sheet = null">No, dejarlo</button>
          <button class="ui-btn red" (click)="deleteConversation()">Sí, borrar</button>
        </div>
      </div>
    </div>

    <div class="ui-toast" *ngIf="toast" [class.error]="toastError">{{ toast }}</div>
  `,
  styles: [`
    .chat { display: flex; flex-direction: column; max-width: 920px; margin: 0 auto;
      height: calc(100dvh - var(--topbar-height) - var(--content-padding) * 2);
      background: var(--color-bg-card); border: 1px solid var(--color-border); border-radius: 24px; overflow: hidden;
      box-shadow: 0 1px 2px rgba(16,24,40,.04), 0 10px 30px rgba(16,24,40,.06); }
    @media (max-width: 767px) {
      .chat { margin: calc(var(--content-padding) * -1); border-radius: 0; border: none; box-shadow: none;
        height: calc(100dvh - var(--topbar-height) - var(--bottom-nav-height) - var(--safe-bottom)); }
      .hide-sm { display: none !important; }
    }

    .head { display: flex; align-items: center; gap: 12px; padding: 12px 16px; border-bottom: 1px solid var(--color-border); flex-shrink: 0; }
    .who { flex: 1; min-width: 0; display: flex; flex-direction: column;
      strong { font-size: 17px; color: var(--color-brown); overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
      span { font-size: 13px; color: var(--color-text-secondary); } }
    .icon-btn { width: 44px; height: 44px; border-radius: 12px; border: none; background: transparent; color: var(--color-text-muted);
      cursor: pointer; display: grid; place-items: center; &:hover { background: #FDE4E2; color: var(--color-error); } }

    .mode { display: flex; align-items: center; gap: 12px; padding: 10px 16px; background: var(--color-forest-light);
      border-bottom: 1px solid var(--color-border); flex-shrink: 0;
      &.human { background: #FFF3E6; } }
    .mode-icon { width: 38px; height: 38px; border-radius: 50%; display: grid; place-items: center; flex-shrink: 0;
      background: var(--color-forest); color: #fff; }
    .mode.human .mode-icon { background: var(--color-primary); }
    .mode-text { flex: 1; min-width: 0; display: flex; flex-direction: column;
      strong { font-size: 15px; color: var(--color-brown); }
      span { font-size: 13px; color: var(--color-text-secondary); } }
    @media (max-width: 480px) { .mode { flex-wrap: wrap; } .mode .ui-btn { width: 100%; } }

    .messages { flex: 1; overflow-y: auto; -webkit-overflow-scrolling: touch; padding: 14px 16px; display: flex;
      flex-direction: column; gap: 6px; background: #EEF3F8; }
    .loading { display: flex; justify-content: center; padding: 24px; }
    .day { display: flex; justify-content: center; margin: 10px 0 4px;
      span { background: rgba(255,255,255,.85); color: var(--color-text-secondary); font-size: 13px; font-weight: 600;
        padding: 4px 12px; border-radius: 999px; box-shadow: 0 1px 2px rgba(0,0,0,.05); } }
    .msg { display: flex; &.out { justify-content: flex-end; } }
    .bubble { max-width: 72%; padding: 8px 12px 6px; border-radius: 4px 16px 16px 16px; background: #fff;
      box-shadow: 0 1px 1px rgba(16,24,40,.08);
      p { font-size: 16px; line-height: 1.45; white-space: pre-wrap; word-break: break-word; color: var(--color-text-primary); }
      &.bot { background: #EAF4FE; border-radius: 16px 4px 16px 16px; }
      &.me { background: #DDF1E1; border-radius: 16px 4px 16px 16px; } }
    @media (max-width: 600px) { .bubble { max-width: 86%; } }
    .author { display: inline-flex; align-items: center; gap: 4px; font-size: 12px; font-weight: 700; color: var(--color-primary-dark); margin-bottom: 2px; }
    .bubble.me .author { color: var(--color-forest); }
    .time { display: block; text-align: right; font-size: 12px; color: var(--color-text-muted); margin-top: 2px; }
    .failed { color: var(--color-error); font-weight: 700; }

    .composer { display: flex; align-items: flex-end; gap: 10px; padding: 10px 12px; border-top: 1px solid var(--color-border);
      background: var(--color-bg-card); flex-shrink: 0;
      textarea { flex: 1; min-height: 50px; max-height: 140px; resize: none; padding: 13px 16px; border-radius: 25px;
        border: 1.5px solid var(--color-border); background: var(--color-bg-input); font-family: inherit; font-size: 16px;
        line-height: 1.4; outline: none; color: var(--color-text-primary);
        &:focus { border-color: var(--color-primary); background: #fff; } } }
    .send { width: 50px; height: 50px; border-radius: 50%; border: none; flex-shrink: 0; cursor: pointer; display: grid; place-items: center;
      background: var(--color-primary); color: #fff; box-shadow: 0 6px 14px rgba(30,136,229,.3);
      &:disabled { opacity: .4; box-shadow: none; cursor: default; } }
    .spinner.white { border-color: rgba(255,255,255,.4); border-top-color: #fff; }
  `]
})
export class ConversationDetailComponent implements OnInit, OnDestroy, AfterViewChecked {
  @ViewChild('scrollAnchor') scrollAnchor!: ElementRef;

  conversationId = '';
  conversation: Conversation | null = null;
  messages: Message[] = [];
  replyText = '';
  loadingMessages = true;
  sending = false;
  busy = false;
  sheet: 'delete' | null = null;
  toast = '';
  toastError = false;
  private toastTimer: any;
  private subs = new Subscription();
  private shouldScrollToBottom = false;

  constructor(private route: ActivatedRoute, private router: Router,
              private api: ApiService, private ws: WebSocketService) {}

  ngOnInit(): void {
    this.conversationId = this.route.snapshot.paramMap.get('id')!;
    this.loadConversation();
    this.loadMessages();
    this.subs.add(this.ws.onNewMessage().subscribe(ev => {
      if (ev.conversationId === this.conversationId) this.loadMessages();
    }));
    this.subs.add(this.ws.onConversationUpdate().subscribe((ev: any) => {
      if (ev?.conversationId === this.conversationId) this.loadConversation();
    }));
  }

  ngOnDestroy(): void { this.subs.unsubscribe(); clearTimeout(this.toastTimer); }

  get isHuman(): boolean { return this.conversation?.status === 'HUMAN_TAKEOVER'; }

  loadConversation(): void {
    this.api.getConversation(this.conversationId).subscribe({
      next: r => this.conversation = r.data,
      error: () => {}
    });
  }

  loadMessages(): void {
    this.api.getMessages(this.conversationId).subscribe({
      next: r => {
        this.messages = r.data?.content || [];
        this.loadingMessages = false;
        this.shouldScrollToBottom = true;
      },
      error: () => this.loadingMessages = false
    });
  }

  ngAfterViewChecked(): void {
    if (this.shouldScrollToBottom) {
      this.shouldScrollToBottom = false;
      try { this.scrollAnchor?.nativeElement?.scrollIntoView({ block: 'end' }); } catch (_) {}
    }
  }

  onKeydown(event: KeyboardEvent): void {
    // En computador: Enter envía y Shift+Enter hace salto de línea. En el celular el botón de enviar.
    if (event.key === 'Enter' && !event.shiftKey && window.matchMedia('(min-width: 768px)').matches) {
      event.preventDefault();
      this.send();
    }
  }

  grow(el: HTMLTextAreaElement): void {
    el.style.height = 'auto';
    el.style.height = Math.min(el.scrollHeight, 140) + 'px';
  }

  send(): void {
    const text = this.replyText.trim();
    if (!text || this.sending) return;
    this.sending = true;
    const doSend = () => this.api.sendMessage(this.conversationId, text).subscribe({
      next: () => { this.replyText = ''; this.sending = false; this.loadMessages(); },
      error: () => { this.sending = false; this.show('No se pudo enviar. Revisa que WhatsApp esté conectado.', true); }
    });
    // Si el bot estaba respondiendo, lo pausamos para que no conteste encima del dueño.
    if (!this.isHuman) {
      this.api.takeover(this.conversationId).subscribe({
        next: () => { if (this.conversation) this.conversation.status = 'HUMAN_TAKEOVER'; doSend(); },
        error: () => doSend()
      });
    } else {
      doSend();
    }
  }

  takeover(): void {
    this.busy = true;
    this.api.takeover(this.conversationId).subscribe({
      next: () => { this.busy = false; if (this.conversation) this.conversation.status = 'HUMAN_TAKEOVER'; this.show('Listo, ahora respondes tú. El bot está en pausa.'); },
      error: () => { this.busy = false; this.show('No se pudo cambiar. Intenta de nuevo.', true); }
    });
  }

  release(): void {
    this.busy = true;
    this.api.releaseConversation(this.conversationId).subscribe({
      next: () => { this.busy = false; if (this.conversation) this.conversation.status = 'AUTO'; this.show('Listo, el bot vuelve a responder este chat.'); },
      error: () => { this.busy = false; this.show('No se pudo cambiar. Intenta de nuevo.', true); }
    });
  }

  deleteConversation(): void {
    this.api.deleteConversation(this.conversationId).subscribe({
      next: () => this.router.navigate(['/conversations']),
      error: () => { this.sheet = null; this.show('No se pudo borrar. Intenta de nuevo.', true); }
    });
  }

  // ── Textos ──────────────────────────────────────────────────────────────

  name(): string {
    const c = this.conversation?.contact;
    return c?.displayName || this.prettyPhone(c?.phone) || 'Cliente';
  }

  initial(): string {
    return (this.name().replace(/[^A-Za-zÁÉÍÓÚÑáéíóúñ0-9]/g, '') || '?').charAt(0).toUpperCase();
  }

  phoneLabel(): string {
    const p = this.conversation?.contact?.phone;
    const pretty = this.prettyPhone(p);
    return pretty && pretty !== p ? pretty : (this.waLink() ? p || '' : 'Número oculto por WhatsApp');
  }

  waLink(): string | null {
    const d = (this.conversation?.contact?.phone || '').replace(/\D/g, '');
    const local = d.length === 12 && d.startsWith('57') ? d.substring(2) : d;
    return local.length === 10 && local.startsWith('3') ? `https://wa.me/57${local}` : null;
  }

  private prettyPhone(p?: string | null): string {
    const d = (p || '').replace(/\D/g, '');
    const local = d.length === 12 && d.startsWith('57') ? d.substring(2) : d;
    return local.length === 10 ? `${local.slice(0, 3)} ${local.slice(3, 6)} ${local.slice(6)}` : '';
  }

  isBotMsg(m: Message): boolean {
    return m.direction === 'OUTBOUND' && m.processedBy !== 'HUMAN';
  }

  text(m: Message): string {
    if (m.content) return m.content;
    switch (m.messageType) {
      case 'IMAGE': return '📷 Envió una foto';
      case 'DOCUMENT': return '📄 Envió un documento';
      case 'AUDIO': return '🎤 Nota de voz';
      case 'VIDEO': return '🎬 Envió un video';
      case 'LOCATION': return '📍 Ubicación';
      case 'STICKER': return 'Sticker';
      default: return 'Archivo adjunto';
    }
  }

  time(iso: string): string {
    return new Date(iso).toLocaleTimeString('es-CO', { hour: 'numeric', minute: '2-digit' });
  }

  showDate(i: number): boolean {
    if (i === 0) return true;
    return new Date(this.messages[i - 1].sentAt).toDateString() !== new Date(this.messages[i].sentAt).toDateString();
  }

  dayLabel(iso: string): string {
    const d = new Date(iso);
    const today = new Date();
    const yesterday = new Date(); yesterday.setDate(today.getDate() - 1);
    if (d.toDateString() === today.toDateString()) return 'Hoy';
    if (d.toDateString() === yesterday.toDateString()) return 'Ayer';
    const s = d.toLocaleDateString('es-CO', { weekday: 'long', day: 'numeric', month: 'long' });
    return s.charAt(0).toUpperCase() + s.slice(1);
  }

  trackById(_: number, msg: Message): string { return msg.id; }

  private show(text: string, isError = false): void {
    this.toast = text;
    this.toastError = isError;
    clearTimeout(this.toastTimer);
    this.toastTimer = setTimeout(() => this.toast = '', 3500);
  }
}

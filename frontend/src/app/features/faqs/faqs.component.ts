import { Component, OnInit } from '@angular/core';
import { ApiService } from '../../core/services/api.service';
import { FaqItem, CreateFaqRequest } from '../../core/models/models';

/**
 * "Respuestas del bot": las preguntas que el bot contesta solo (horarios, precios, parqueadero…).
 * Cada una es una tarjeta con su respuesta, cuántas veces se usó y un interruptor para apagarla.
 */
@Component({
  selector: 'app-faqs',
  template: `
    <div class="ui-page faqs">
      <header class="ui-head">
        <div class="ui-head-text">
          <h1>Respuestas del bot</h1>
          <p>Las preguntas que el bot contesta solo. Si algo cambia en el restaurante (precios, horarios), cámbialo aquí.</p>
        </div>
        <button class="ui-btn" (click)="openNew()"><app-icon name="plus" [size]="20"></app-icon> Nueva respuesta</button>
      </header>

      <div class="summary" *ngIf="faqs.length">
        <span><b>{{ activeFaqs }}</b> encendidas</span>
        <span><b>{{ totalMatches | number }}</b> veces respondió el bot con ellas</span>
      </div>

      <label class="ui-search" *ngIf="faqs.length">
        <app-icon name="search" [size]="20"></app-icon>
        <input type="search" [(ngModel)]="search" placeholder="Buscar: parqueadero, precio, horario…">
      </label>

      <div class="ui-empty" *ngIf="loaded && !faqs.length">
        <app-icon name="help" [size]="32"></app-icon>
        <strong>Todavía no hay respuestas</strong>
        <p>Agrega las preguntas que más hacen los clientes para que el bot las conteste solo.</p>
        <button class="ui-btn" (click)="openNew()">Crear la primera</button>
      </div>

      <div class="ui-empty" *ngIf="faqs.length && !filtered.length">
        <strong>No encontré "{{ search }}"</strong>
        <p>Prueba con otra palabra.</p>
      </div>

      <div class="grid">
        <article class="faq" *ngFor="let f of filtered; trackBy: trackById" [class.off]="!f.isActive">
          <div class="faq-top">
            <h3>{{ f.question }}</h3>
            <label class="toggle" [title]="f.isActive ? 'Apagar' : 'Encender'">
              <input type="checkbox" [checked]="f.isActive" (change)="toggle(f)"><span></span>
            </label>
          </div>
          <p class="answer">{{ f.answer }}</p>
          <div class="faq-bottom">
            <span class="uses">{{ f.isActive ? (f.matchCount ? 'La usó ' + f.matchCount + (f.matchCount === 1 ? ' vez' : ' veces') : 'Aún no la ha usado') : 'Apagada: el bot no la usa' }}</span>
            <button class="ui-btn small line" (click)="edit(f)"><app-icon name="edit" [size]="16"></app-icon> Editar</button>
          </div>
        </article>
      </div>
    </div>

    <!-- Crear / editar -->
    <div class="ui-sheet-bg" *ngIf="sheet" (click)="close()">
      <div class="ui-sheet wide" (click)="$event.stopPropagation()">
        <span class="ui-sheet-handle"></span>

        <ng-container *ngIf="sheet === 'form'">
          <h3>{{ editingId ? 'Editar respuesta' : 'Nueva respuesta' }}</h3>
          <p class="ui-sheet-sub">Escribe la pregunta como la haría un cliente y la respuesta tal cual la enviaría el bot.</p>
          <div class="ui-sheet-body">
            <label class="ui-field">Pregunta del cliente
              <input [(ngModel)]="form.question" placeholder="¿Tienen parqueadero?">
            </label>
            <label class="ui-field">Respuesta del bot
              <textarea rows="6" [(ngModel)]="form.answer" placeholder="Sí 🚗 tenemos parqueadero gratis para clientes."></textarea>
            </label>
            <label class="ui-field">Palabras que la activan
              <small>Separadas por coma. Si el cliente escribe alguna, el bot usa esta respuesta.</small>
              <input [(ngModel)]="keywordsRaw" placeholder="parqueadero, parqueo, carro, moto">
            </label>
            <button class="adv" (click)="advanced = !advanced">{{ advanced ? 'Ocultar' : 'Mostrar' }} opción avanzada</button>
            <label class="ui-field" *ngIf="advanced">Importancia (0 a 100)
              <small>Si dos respuestas se parecen, gana la de número más alto.</small>
              <input type="number" min="0" max="100" [(ngModel)]="form.priority">
            </label>
          </div>
          <div class="ui-sheet-actions">
            <button class="ui-btn soft" (click)="close()">Cancelar</button>
            <button class="ui-btn" (click)="save()" [disabled]="saving || !form.question.trim() || !form.answer.trim()">
              {{ editingId ? 'Guardar cambios' : 'Crear respuesta' }}
            </button>
          </div>
          <button *ngIf="editingId" class="danger-link" (click)="sheet = 'delete'">
            <app-icon name="trash" [size]="16"></app-icon> Borrar esta respuesta
          </button>
        </ng-container>

        <ng-container *ngIf="sheet === 'delete'">
          <h3>¿Borrar esta respuesta?</h3>
          <p class="ui-sheet-sub">"{{ form.question }}". Si solo quieres que el bot deje de usarla un tiempo, mejor apágala con el interruptor.</p>
          <div class="ui-sheet-actions">
            <button class="ui-btn soft" (click)="sheet = 'form'">No, volver</button>
            <button class="ui-btn red" (click)="remove()">Sí, borrar</button>
          </div>
        </ng-container>
      </div>
    </div>

    <div class="ui-toast" *ngIf="toast" [class.error]="toastError">{{ toast }}</div>
  `,
  styles: [`
    .faqs { max-width: 1100px; }
    .summary { display: flex; flex-wrap: wrap; gap: 8px 18px; margin-bottom: 12px; color: var(--color-text-secondary);
      b { color: var(--color-brown); font-size: 17px; } }
    .ui-search { margin-bottom: 16px; }
    .grid { display: grid; gap: 12px; grid-template-columns: repeat(auto-fill, minmax(320px, 1fr)); }
    @media (max-width: 600px) { .grid { grid-template-columns: 1fr; } }
    .faq { display: flex; flex-direction: column; gap: 8px; padding: 16px; border-radius: 20px; background: var(--color-bg-card);
      border: 1px solid var(--color-border); box-shadow: 0 1px 2px rgba(43,27,16,.04);
      &.off { background: #F7F2EC; h3, .answer { opacity: .6; } } }
    .faq-top { display: flex; gap: 12px; align-items: flex-start; justify-content: space-between;
      h3 { font-size: 17px; font-weight: 700; color: var(--color-brown); line-height: 1.3; } }
    .answer { font-size: 15px; color: var(--color-text-secondary); line-height: 1.45; white-space: pre-line;
      display: -webkit-box; -webkit-line-clamp: 4; -webkit-box-orient: vertical; overflow: hidden; }
    .faq-bottom { display: flex; align-items: center; justify-content: space-between; gap: 10px; margin-top: auto; padding-top: 6px; }
    .uses { font-size: 13px; color: var(--color-text-muted); }
    .toggle { flex-shrink: 0; cursor: pointer;
      input { position: absolute; opacity: 0; width: 0; height: 0; }
      span { display: block; width: 48px; height: 28px; border-radius: 999px; background: #D9CDBF; position: relative; transition: background .15s;
        &::after { content: ''; position: absolute; top: 3px; left: 3px; width: 22px; height: 22px; border-radius: 50%; background: #fff;
          box-shadow: 0 1px 3px rgba(0,0,0,.2); transition: transform .15s; } }
      input:checked + span { background: var(--color-forest); &::after { transform: translateX(20px); } } }
    .adv { align-self: flex-start; border: none; background: none; color: var(--color-primary-dark); font-family: inherit;
      font-size: 14px; font-weight: 600; cursor: pointer; padding: 4px 0; }
    .danger-link { display: flex; align-items: center; justify-content: center; gap: 6px; width: 100%; margin-top: 14px; border: none;
      background: none; color: var(--color-error); font-family: inherit; font-size: 14px; font-weight: 600; cursor: pointer; padding: 8px; }
  `]
})
export class FaqsComponent implements OnInit {
  faqs: FaqItem[] = [];
  loaded = false;
  search = '';
  sheet: 'form' | 'delete' | null = null;
  editingId: string | null = null;
  advanced = false;
  saving = false;
  keywordsRaw = '';
  form: CreateFaqRequest = { question: '', answer: '', keywords: [], priority: 0 };
  toast = '';
  toastError = false;
  private toastTimer: any;

  constructor(private api: ApiService) {}

  ngOnInit(): void { this.load(); }

  get activeFaqs(): number { return this.faqs.filter(f => f.isActive).length; }
  get totalMatches(): number { return this.faqs.reduce((s, f) => s + (f.matchCount || 0), 0); }

  get filtered(): FaqItem[] {
    const q = this.norm(this.search);
    if (!q) return this.faqs;
    return this.faqs.filter(f => this.norm(f.question + ' ' + f.answer + ' ' + (f.keywords || []).join(' ')).includes(q));
  }

  load(): void {
    this.api.getFaqs().subscribe({
      next: r => {
        // Las más usadas primero: son las que el dueño más querrá revisar.
        this.faqs = (r.data || []).sort((a, b) => Number(b.isActive) - Number(a.isActive) || (b.matchCount || 0) - (a.matchCount || 0));
        this.loaded = true;
      },
      error: () => { this.loaded = true; this.show('No pude cargar las respuestas.', true); }
    });
  }

  openNew(): void {
    this.editingId = null;
    this.form = { question: '', answer: '', keywords: [], priority: 0 };
    this.keywordsRaw = '';
    this.advanced = false;
    this.sheet = 'form';
  }

  edit(f: FaqItem): void {
    this.editingId = f.id;
    this.form = { question: f.question, answer: f.answer, keywords: f.keywords || [], priority: f.priority || 0 };
    this.keywordsRaw = (f.keywords || []).join(', ');
    this.advanced = false;
    this.sheet = 'form';
  }

  close(): void { this.sheet = null; this.saving = false; }

  save(): void {
    if (!this.form.question.trim() || !this.form.answer.trim()) return;
    this.saving = true;
    this.form.keywords = this.keywordsRaw.split(',').map(k => k.trim().toLowerCase()).filter(Boolean);
    const obs = this.editingId ? this.api.updateFaq(this.editingId, this.form) : this.api.createFaq(this.form);
    obs.subscribe({
      next: () => { this.close(); this.show(this.editingId ? 'Cambios guardados' : 'Respuesta creada'); this.load(); },
      error: () => { this.saving = false; this.show('No se pudo guardar. Intenta de nuevo.', true); }
    });
  }

  toggle(f: FaqItem): void {
    this.api.toggleFaq(f.id).subscribe({
      next: () => { this.show(f.isActive ? 'Apagada: el bot ya no la usa' : 'Encendida: el bot la vuelve a usar'); this.load(); },
      error: () => this.show('No se pudo cambiar.', true)
    });
  }

  remove(): void {
    if (!this.editingId) return;
    this.api.deleteFaq(this.editingId).subscribe({
      next: () => { this.close(); this.show('Respuesta borrada'); this.load(); },
      error: () => this.show('No se pudo borrar.', true)
    });
  }

  trackById(_: number, f: FaqItem): string { return f.id; }

  private norm(s: string): string {
    return (s || '').toLowerCase().normalize('NFD').replace(/[̀-ͯ]/g, '').trim();
  }

  private show(text: string, isError = false): void {
    this.toast = text;
    this.toastError = isError;
    clearTimeout(this.toastTimer);
    this.toastTimer = setTimeout(() => this.toast = '', 3500);
  }
}

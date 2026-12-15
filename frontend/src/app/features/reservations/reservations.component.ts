import { Component, OnDestroy, OnInit } from '@angular/core';
import { DomSanitizer, SafeUrl } from '@angular/platform-browser';
import { ApiService } from '../../core/services/api.service';
import {
  CapacityRule, CelebrationType, Reservation, ReservationBlock, ReservationFilter, ReservationReceipt,
  ReservationSettings, ReservationStats, ReservationStatus, ReservationType, SlotAvailability
} from '../../core/models/models';

type Tab = 'list' | 'availability' | 'settings';
type Quick = 'upcoming' | 'review' | 'unpaid' | 'confirmed' | 'cancelled' | 'all';
type Sheet = 'receipts' | 'reject' | 'markPaid' | 'cancel' | 'block' | 'create' | 'edit' | null;

interface ReceiptView { receipt: ReservationReceipt; isImage: boolean; url: string; safeUrl: SafeUrl; }

interface EditForm {
  r: Reservation; customerName: string; notes: string; date: string; time: string; partySize: number;
  type: ReservationType; celebrationType: CelebrationType | ''; honorees: number | null; slots: string[]; busy: boolean;
}

interface CreateForm {
  customerName: string; phoneNumber: string; receiptPhone: string; type: ReservationType; date: string; time: string;
  partySize: number; celebrationType: CelebrationType | ''; honorees: number | null; notes: string;
  status: ReservationStatus; slots: string[]; busy: boolean; key: string;
}

interface DayGroup { date: string; label: string; people: number; items: Reservation[]; }

/**
 * Reservas. NO contiene reglas de negocio: precios, cupos, días y horarios los decide el backend
 * (ReservationService). Esta pantalla solo muestra datos y llama a la API, con palabras sencillas
 * y ventanas propias (nada de cuadros de diálogo del navegador).
 */
@Component({
  selector: 'app-reservations',
  template: `
    <div class="ui-page">
      <header class="ui-head">
        <div class="ui-head-text">
          <h1>Reservas</h1>
          <p>Las que hacen los clientes por WhatsApp llegan solas. También puedes crear una a mano.</p>
        </div>
        <button class="ui-btn" (click)="openCreate()"><app-icon name="plus" [size]="20"></app-icon> Nueva reserva</button>
      </header>

      <!-- Resumen -->
      <div class="tiles" *ngIf="stats">
        <div class="tile"><strong>{{ stats.reservationsToday }}</strong><span>Reservas hoy</span></div>
        <div class="tile"><strong>{{ stats.peopleToday }}</strong><span>Personas hoy</span></div>
        <button class="tile" [class.alert]="stats.pendingPayments > 0" (click)="setTab('list'); setQuick('unpaid')">
          <strong>{{ stats.pendingPayments }}</strong><span>Sin pagar</span>
        </button>
        <div class="tile"><strong>{{ stats.remainingCapacityToday }}</strong><span>Cupos libres hoy</span></div>
      </div>

      <div class="ui-seg main-tabs">
        <button [class.on]="tab === 'list'" (click)="setTab('list')"><app-icon name="calendar" [size]="18"></app-icon> Lista</button>
        <button [class.on]="tab === 'availability'" (click)="setTab('availability')"><app-icon name="users" [size]="18"></app-icon> Cupos</button>
        <button [class.on]="tab === 'settings'" (click)="setTab('settings')"><app-icon name="settings" [size]="18"></app-icon> Precios y horarios</button>
      </div>

      <!-- ══════════ LISTA ══════════ -->
      <section *ngIf="tab === 'list'">
        <label class="ui-search">
          <app-icon name="search" [size]="20"></app-icon>
          <input type="search" placeholder="Buscar nombre, celular o # de reserva" [(ngModel)]="query" (keyup.enter)="load()" (search)="load()">
        </label>
        <div class="ui-chips quick">
          <button class="ui-chip" *ngFor="let q of quicks" [class.on]="quick === q.key" (click)="setQuick(q.key)">{{ q.label }}</button>
          <button class="ui-chip" [class.on]="showDates" (click)="showDates = !showDates">
            <app-icon name="calendar" [size]="16"></app-icon> Fechas
          </button>
        </div>
        <div class="dates" *ngIf="showDates">
          <label class="ui-field">Desde<input type="date" [(ngModel)]="filter.from" (change)="load()"></label>
          <label class="ui-field">Hasta<input type="date" [(ngModel)]="filter.to" (change)="load()"></label>
          <label class="ui-field">Tipo
            <select [(ngModel)]="typeFilter" (change)="load()">
              <option value="">Normal y VIP</option><option value="NORMAL">Solo normal</option><option value="VIP">Solo VIP</option>
            </select>
          </label>
        </div>

        <div class="ui-empty" *ngIf="loaded && !groups.length">
          <app-icon name="calendar" [size]="32"></app-icon>
          <strong>No hay reservas aquí</strong>
          <p>Prueba con otro filtro o toca "Todas".</p>
        </div>

        <div class="day" *ngFor="let g of groups">
          <div class="day-head">
            <span class="day-name">{{ g.label }}</span>
            <span class="day-line"></span>
            <span class="day-people">{{ g.people }} {{ g.people === 1 ? 'persona' : 'personas' }}</span>
          </div>

          <article class="res" *ngFor="let r of g.items; trackBy: trackById" [class.vip]="r.reservationType === 'VIP'"
                   [class.dim]="r.status === 'CANCELLED' || r.status === 'EXPIRED'">
            <div class="res-time">{{ fmtTime(r.time) }}</div>
            <div class="res-main">
              <div class="res-top">
                <div class="res-name">
                  <strong>{{ r.customerName }}</strong>
                  <span>{{ r.partySize }} {{ r.partySize === 1 ? 'persona' : 'personas' }}<ng-container
                    *ngIf="isCelebration(r.celebrationType)"> · {{ celebrationShort(r.celebrationType) }}</ng-container><ng-container
                    *ngIf="r.reservationType === 'VIP'"> · <b class="vip-txt">Espacio VIP</b></ng-container></span>
                </div>
                <span class="ui-pill" [ngClass]="pillClass(r)"><i></i>{{ statusText(r) }}</span>
              </div>
              <div class="res-info">
                <span>Reserva #{{ r.reservationNumber }}</span>
                <span *ngIf="r.totalPrice > 0">Valor {{ money(r.totalPrice) }}</span>
                <span *ngIf="r.totalPrice <= 0">Sin costo</span>
                <span *ngIf="r.cancelReason && (r.status === 'CANCELLED' || r.status === 'EXPIRED')">Motivo: {{ r.cancelReason }}</span>
              </div>
              <p class="res-notes" *ngIf="r.notes">📝 {{ r.notes }}</p>
              <div class="res-actions">
                <button *ngIf="r.status === 'PAYMENT_RECEIPT_SENT'" class="ui-btn small" (click)="openReceipts(r)">
                  <app-icon name="eye" [size]="18"></app-icon> Revisar pago
                </button>
                <button *ngIf="r.status === 'PENDING' || r.status === 'PAYMENT_PENDING'" class="ui-btn small green" (click)="askMarkPaid(r)">
                  <app-icon name="check" [size]="18"></app-icon> Ya pagó
                </button>
                <button *ngIf="r.hasReceipt && r.status !== 'PAYMENT_RECEIPT_SENT'" class="ui-btn small line" (click)="openReceipts(r)">
                  <app-icon name="receipt" [size]="18"></app-icon> Ver comprobante
                </button>
                <a *ngIf="waLink(r.phoneNumber) as link" class="ui-btn small line" [href]="link" target="_blank" rel="noopener">
                  <app-icon name="whatsapp" [size]="18"></app-icon> Escribirle
                </a>
                <button *ngIf="canAct(r) || r.status === 'CONFIRMED'" class="ui-btn small line" (click)="openEdit(r)">
                  <app-icon name="edit" [size]="18"></app-icon> Cambiar
                </button>
                <label *ngIf="canAct(r)" class="ui-btn small line file">
                  <app-icon name="upload" [size]="18"></app-icon> Subir comprobante
                  <input type="file" hidden accept="image/*,application/pdf" (change)="upload(r, $event)">
                </label>
                <button *ngIf="canAct(r) || r.status === 'CONFIRMED'" class="link-danger" (click)="askCancel(r)">Cancelar reserva</button>
              </div>
            </div>
          </article>
        </div>
        <p class="count" *ngIf="reservations.length">{{ reservations.length }} {{ reservations.length === 1 ? 'reserva' : 'reservas' }}</p>
      </section>

      <!-- ══════════ CUPOS ══════════ -->
      <section *ngIf="tab === 'availability'">
        <div class="card avail-head">
          <label class="ui-field">¿Qué día quieres ver?<input type="date" [(ngModel)]="availDate" (change)="loadAvailability()"></label>
          <button class="ui-btn line" *ngIf="availDate && daySlots.length" (click)="askBlock(null)">
            <app-icon name="lock" [size]="18"></app-icon> Cerrar todo el día
          </button>
        </div>

        <div class="ui-empty" *ngIf="!daySlots.length">
          <app-icon name="calendar" [size]="32"></app-icon>
          <strong>Ese día no se atiende</strong>
          <p>El restaurante solo recibe reservas los días habilitados en "Precios y horarios".</p>
        </div>

        <div class="slot" *ngFor="let s of daySlots" [class.closed]="s.blocked">
          <div class="slot-top">
            <span class="slot-time">{{ fmtTime(s.time) }}</span>
            <span class="ui-pill" [ngClass]="s.blocked ? 'bad' : s.passed ? 'off' : pct(s) >= 90 ? 'bad' : pct(s) >= 60 ? 'wait' : 'ok'">
              <i></i>{{ s.blocked ? 'Cerrado' : s.passed ? 'Ya pasó' : pct(s) >= 100 ? 'Lleno' : 'Quedan ' + s.normal.available + ' cupos' }}
            </span>
          </div>
          <div class="bar"><div class="fill" [ngClass]="barClass(s)" [style.width.%]="pct(s)"></div></div>
          <div class="slot-bottom">
            <span>{{ s.normal.reserved }} de {{ s.normal.capacity }} personas reservadas · VIP {{ s.vip.available > 0 ? 'libre' : 'ocupado' }}</span>
            <button class="ui-btn small line" *ngIf="!s.blocked && !s.passed" (click)="askBlock(s)">
              <app-icon name="lock" [size]="16"></app-icon> Cerrar este horario
            </button>
            <button class="ui-btn small green" *ngIf="s.blocked" (click)="unblockSlot(s)">Abrir de nuevo</button>
          </div>
        </div>

        <ng-container *ngIf="blocks.length">
          <h2 class="ui-section-title">Días y horarios cerrados</h2>
          <div class="card list-card">
            <div class="rule" *ngFor="let b of blocks">
              <div><strong>{{ fmtDate(b.date) }}</strong> · {{ b.slotTime ? fmtTime(b.slotTime) : 'Todo el día' }}
                <span class="muted" *ngIf="b.reason"> — {{ b.reason }}</span></div>
              <button class="ui-btn small line" (click)="deleteBlock(b)">Abrir</button>
            </div>
          </div>
        </ng-container>
      </section>

      <!-- ══════════ PRECIOS Y HORARIOS ══════════ -->
      <section *ngIf="tab === 'settings' && cfg as c" class="settings">
        <div class="card">
          <h3>Precios</h3>
          <p class="muted">Valores en pesos. El bot los usa para calcular lo que paga cada cliente.</p>
          <div class="ui-grid">
            <label class="ui-field">Reserva normal<small>0 = solo guardar el espacio, sin costo</small><input type="number" min="0" [(ngModel)]="c.normalPrice"></label>
            <label class="ui-field">Celebración (postre + decoración)<small>Incluye 1 homenajeado</small><input type="number" min="0" [(ngModel)]="c.celebrationPrice"></label>
            <label class="ui-field">Cada homenajeado adicional<small>Se suma al paquete de celebración</small><input type="number" min="0" [(ngModel)]="c.extraHonoreePrice"></label>
            <label class="ui-field">Espacio VIP<small>Precio por todo el espacio</small><input type="number" min="0" [(ngModel)]="c.vipPrice"></label>
          </div>
        </div>

        <div class="card">
          <h3>Cupos</h3>
          <div class="ui-grid">
            <label class="ui-field">Personas por horario<small>Cuántas personas caben en cada hora</small><input type="number" min="1" [(ngModel)]="c.defaultSlotCapacity"></label>
            <label class="ui-field">Máximo de personas por reserva<small>0 = sin límite. Grupos más grandes pasan contigo</small><input type="number" min="0" [(ngModel)]="c.maxPartySize"></label>
            <label class="ui-field">Personas en el espacio VIP<small>Hay un solo VIP por día</small><input type="number" min="1" [(ngModel)]="c.vipCapacity"></label>
          </div>
          <label class="toggle"><input type="checkbox" [(ngModel)]="c.vipConsumesNormalCapacity"><span></span>
            La reserva VIP también descuenta cupos de las normales</label>
        </div>

        <div class="card">
          <h3>Días y horas</h3>
          <p class="muted">Reserva normal: sábados y lunes festivos. VIP: sábados, domingos y lunes festivos.</p>
          <div class="ui-chips wrap">
            <button class="ui-chip" *ngFor="let d of days" [class.on]="c.operatingDays.includes(d.key)" (click)="toggleDay(c, d.key)">
              <app-icon *ngIf="c.operatingDays.includes(d.key)" name="check" [size]="16"></app-icon>{{ d.label }}
            </button>
          </div>
          <label class="toggle"><input type="checkbox" [(ngModel)]="c.openOnHolidayMondays"><span></span>
            Abrir también los lunes festivos</label>
          <div class="ui-grid">
            <label class="ui-field">Primera hora para reservar<input type="time" [(ngModel)]="c.reservationStartTime"></label>
            <label class="ui-field">Última hora para reservar<input type="time" [(ngModel)]="c.reservationEndTime"></label>
            <label class="ui-field">Minutos entre un horario y otro<input type="number" min="5" step="5" [(ngModel)]="c.slotIntervalMinutes"></label>
            <label class="ui-field">Minutos para pagar antes de soltar el cupo<small>Interno, el cliente no lo ve</small><input type="number" min="1" [(ngModel)]="c.holdMinutes"></label>
          </div>
        </div>

        <div class="card">
          <h3>Mensaje con los datos de pago</h3>
          <p class="muted">El bot se lo envía al cliente cuando tiene que pagar.</p>
          <label class="ui-field"><textarea rows="5" [(ngModel)]="c.paymentInstructions"></textarea></label>
        </div>

        <div class="save-bar"><button class="ui-btn block" (click)="saveSettings(c)"><app-icon name="check" [size]="20"></app-icon> Guardar cambios</button></div>

        <div class="card">
          <h3>Cupos especiales</h3>
          <p class="muted">Para cambiar cuántas personas caben un día o una hora en particular.</p>
          <div class="rule" *ngFor="let r of rules">
            <div>{{ dayLabel(r.dayOfWeek) }} · {{ r.slotTime ? fmtTime(r.slotTime) : 'todas las horas' }} → <strong>{{ r.capacity }} personas</strong></div>
            <button class="ui-btn small line" (click)="deleteRule(r)">Quitar</button>
          </div>
          <div class="rule-add">
            <label class="ui-field">Día
              <select [(ngModel)]="ruleForm.dayOfWeek"><option value="">Todos los días</option><option *ngFor="let d of days" [value]="d.key">{{ d.label }}</option></select>
            </label>
            <label class="ui-field">Hora (opcional)<input type="time" [(ngModel)]="ruleForm.slotTime"></label>
            <label class="ui-field">Personas<input type="number" min="0" [(ngModel)]="ruleForm.capacity"></label>
            <button class="ui-btn line" (click)="addRule()"><app-icon name="plus" [size]="18"></app-icon> Agregar</button>
          </div>
        </div>
      </section>
    </div>

    <!-- ══════════ VENTANAS ══════════ -->
    <div class="ui-sheet-bg" *ngIf="sheet" (click)="closeSheet()">
      <div class="ui-sheet" [class.wide]="sheet === 'create' || sheet === 'edit' || sheet === 'receipts'" (click)="$event.stopPropagation()">
        <span class="ui-sheet-handle"></span>

        <!-- Comprobantes -->
        <ng-container *ngIf="sheet === 'receipts' && target as t">
          <h3>Pago de {{ t.customerName }}</h3>
          <p class="ui-sheet-sub">Reserva #{{ t.reservationNumber }} · {{ money(t.totalPrice) }}</p>
          <div class="ui-sheet-body">
            <div class="receipt-loading" *ngIf="!receiptViews.length"><div class="spinner"></div></div>
            <div class="receipt" *ngFor="let v of receiptViews">
              <span class="ui-pill" [ngClass]="v.receipt.status === 'ACCEPTED' ? 'ok' : v.receipt.status === 'REJECTED' ? 'bad' : 'pay'">
                <i></i>{{ v.receipt.status === 'ACCEPTED' ? 'Aprobado' : v.receipt.status === 'REJECTED' ? 'Rechazado' : 'Por revisar' }}
                · {{ v.receipt.uploadedAt | date:'d MMM, h:mm a' }}</span>
              <p class="muted" *ngIf="v.receipt.reviewNote">Motivo: {{ v.receipt.reviewNote }}</p>
              <img *ngIf="v.isImage" [src]="v.safeUrl" alt="Comprobante de pago">
              <a *ngIf="!v.isImage" class="ui-btn line small" [href]="v.safeUrl" target="_blank" rel="noopener">Abrir el PDF</a>
            </div>
          </div>
          <ng-container *ngIf="t.status === 'PAYMENT_RECEIPT_SENT'; else closeOnly">
            <p class="question">¿El dinero ya llegó a la cuenta del restaurante (Nequi o Llave)?</p>
            <div class="ui-sheet-actions">
              <button class="ui-btn soft" (click)="sheet = 'reject'">No, rechazar</button>
              <button class="ui-btn green" (click)="confirmPaid(t)" [disabled]="busy"><app-icon name="check" [size]="20"></app-icon> Sí, el pago llegó</button>
            </div>
          </ng-container>
          <ng-template #closeOnly><div class="ui-sheet-actions one"><button class="ui-btn soft" (click)="closeSheet()">Cerrar</button></div></ng-template>
        </ng-container>

        <!-- Rechazar -->
        <ng-container *ngIf="sheet === 'reject' && target as t">
          <h3>¿Por qué no es válido?</h3>
          <p class="ui-sheet-sub">Le enviaremos este motivo a {{ t.customerName }} y le pediremos otro comprobante.</p>
          <div class="ui-sheet-body">
            <div class="ui-reasons">
              <button *ngFor="let rs of rejectReasons" [class.on]="note === rs" (click)="note = rs">{{ rs }}</button>
            </div>
            <label class="ui-field"><textarea rows="2" [(ngModel)]="note" placeholder="O escribe otro motivo"></textarea></label>
          </div>
          <div class="ui-sheet-actions">
            <button class="ui-btn soft" (click)="closeSheet()">Cancelar</button>
            <button class="ui-btn red" (click)="rejectReceipt(t)" [disabled]="!note.trim() || busy">Rechazar y avisar</button>
          </div>
        </ng-container>

        <!-- Marcar pagada -->
        <ng-container *ngIf="sheet === 'markPaid' && target as t">
          <h3>¿{{ t.customerName }} ya pagó?</h3>
          <p class="ui-sheet-sub">Úsalo si recibiste el pago por otro medio (efectivo, transferencia). La reserva queda
            <b>confirmada</b> y le avisamos al cliente por WhatsApp.</p>
          <p class="warn" *ngIf="!t.hasReceipt"><app-icon name="alert" [size]="18"></app-icon> Esta reserva no tiene comprobante. Revisa la cuenta antes de confirmar.</p>
          <div class="ui-sheet-actions">
            <button class="ui-btn soft" (click)="closeSheet()">Todavía no</button>
            <button class="ui-btn green" (click)="confirmPaid(t)" [disabled]="busy"><app-icon name="check" [size]="20"></app-icon> Sí, ya pagó</button>
          </div>
        </ng-container>

        <!-- Cancelar -->
        <ng-container *ngIf="sheet === 'cancel' && target as t">
          <h3>¿Cancelar la reserva de {{ t.customerName }}?</h3>
          <p class="ui-sheet-sub">{{ fmtDate(t.date) }}, {{ fmtTime(t.time) }} · {{ t.partySize }} personas. El cupo queda libre para otros clientes.</p>
          <div class="ui-sheet-body">
            <div class="ui-reasons">
              <button *ngFor="let rs of cancelReasons" [class.on]="note === rs" (click)="note = rs">{{ rs }}</button>
            </div>
            <label class="ui-field"><textarea rows="2" [(ngModel)]="note" placeholder="Otro motivo (opcional)"></textarea></label>
          </div>
          <div class="ui-sheet-actions">
            <button class="ui-btn soft" (click)="closeSheet()">No, dejarla</button>
            <button class="ui-btn red" (click)="cancelReservation(t)" [disabled]="busy">Sí, cancelar</button>
          </div>
        </ng-container>

        <!-- Cerrar horario / día -->
        <ng-container *ngIf="sheet === 'block'">
          <h3>{{ blockSlot ? '¿Cerrar las ' + fmtTime(blockSlot.time) + '?' : '¿Cerrar todo el ' + fmtDate(availDate) + '?' }}</h3>
          <p class="ui-sheet-sub">El bot no ofrecerá {{ blockSlot ? 'ese horario' : 'ese día' }} a nadie. Las reservas que ya existen no se cancelan.</p>
          <div class="ui-sheet-body">
            <label class="ui-field">Motivo (opcional)<input type="text" [(ngModel)]="note" placeholder="Ej: evento privado"></label>
          </div>
          <div class="ui-sheet-actions">
            <button class="ui-btn soft" (click)="closeSheet()">Volver</button>
            <button class="ui-btn" (click)="confirmBlock()" [disabled]="busy"><app-icon name="lock" [size]="18"></app-icon> Sí, cerrar</button>
          </div>
        </ng-container>

        <!-- Nueva reserva -->
        <ng-container *ngIf="sheet === 'create' && create as f">
          <h3>Nueva reserva</h3>
          <p class="ui-sheet-sub">Se revisan los cupos igual que en WhatsApp y el valor se calcula solo.</p>
          <div class="ui-sheet-body">
            <div class="ui-grid">
              <label class="ui-field">Nombre del cliente<input type="text" [(ngModel)]="f.customerName" autocomplete="off"></label>
              <label class="ui-field">Celular<input type="tel" inputmode="numeric" placeholder="300 123 4567" [(ngModel)]="f.phoneNumber"></label>
            </div>
            <div class="field-label">Tipo de reserva</div>
            <div class="ui-seg">
              <button [class.on]="f.type === 'NORMAL'" (click)="f.type = 'NORMAL'; f.slots = []">Normal</button>
              <button [class.on]="f.type === 'VIP'" (click)="f.type = 'VIP'; f.slots = []">Espacio VIP</button>
            </div>
            <div class="ui-grid">
              <label class="ui-field">Día<input type="date" [(ngModel)]="f.date" (change)="f.slots = []"></label>
              <label class="ui-field">Personas<input type="number" min="1" inputmode="numeric" [(ngModel)]="f.partySize" (change)="f.slots = []"></label>
            </div>
            <div>
              <div class="field-label">Hora</div>
              <div class="ui-chips wrap" *ngIf="f.slots.length">
                <button class="ui-chip" *ngFor="let s of f.slots" [class.on]="f.time === s" (click)="f.time = s">{{ fmtTime(s) }}</button>
              </div>
              <button class="ui-btn line small" (click)="loadSlots('create')"><app-icon name="clock" [size]="18"></app-icon> Ver horas disponibles</button>
              <p class="muted small" *ngIf="f.time">Elegiste: <b>{{ fmtTime(f.time) }}</b></p>
            </div>
            <div class="ui-grid">
              <label class="ui-field">¿Celebran algo?
                <select [(ngModel)]="f.celebrationType">
                  <option value="">No, solo guardar el espacio</option>
                  <option *ngFor="let c of celebrationOptions" [value]="c.key">{{ c.label }}</option>
                </select>
              </label>
              <label class="ui-field" *ngIf="f.celebrationType && f.celebrationType !== 'NONE'">¿Cuántos homenajeados?
                <input type="number" min="1" [(ngModel)]="f.honorees">
              </label>
              <label class="ui-field">¿Ya pagó?
                <select [(ngModel)]="f.status">
                  <option value="PAYMENT_PENDING">Todavía no</option>
                  <option value="CONFIRMED">Sí, ya pagó (queda confirmada)</option>
                </select>
              </label>
            </div>
            <label class="ui-field">Notas (opcional)<textarea rows="2" [(ngModel)]="f.notes"></textarea></label>
          </div>
          <div class="ui-sheet-actions">
            <button class="ui-btn soft" (click)="closeSheet()">Cancelar</button>
            <button class="ui-btn" [disabled]="f.busy" (click)="submitCreate(f)">Crear reserva</button>
          </div>
        </ng-container>

        <!-- Cambiar -->
        <ng-container *ngIf="sheet === 'edit' && edit as e">
          <h3>Cambiar reserva #{{ e.r.reservationNumber }}</h3>
          <p class="ui-sheet-sub">Ahora: {{ fmtDate(e.r.date) }}, {{ fmtTime(e.r.time) }} · {{ e.r.partySize }} personas. Si cambia el valor, se recalcula solo.</p>
          <div class="ui-sheet-body">
            <label class="ui-field">Nombre del cliente<input type="text" [(ngModel)]="e.customerName"></label>
            <div class="ui-seg">
              <button [class.on]="e.type === 'NORMAL'" (click)="e.type = 'NORMAL'; e.slots = []">Normal</button>
              <button [class.on]="e.type === 'VIP'" (click)="e.type = 'VIP'; e.slots = []">Espacio VIP</button>
            </div>
            <div class="ui-grid">
              <label class="ui-field">Día<input type="date" [(ngModel)]="e.date" (change)="e.slots = []"></label>
              <label class="ui-field">Personas<input type="number" min="1" [(ngModel)]="e.partySize" (change)="e.slots = []"></label>
            </div>
            <div>
              <div class="field-label">Hora: <b>{{ fmtTime(e.time) }}</b></div>
              <div class="ui-chips wrap" *ngIf="e.slots.length">
                <button class="ui-chip" *ngFor="let s of e.slots" [class.on]="e.time === s" (click)="e.time = s">{{ fmtTime(s) }}</button>
              </div>
              <button class="ui-btn line small" (click)="loadSlots('edit')"><app-icon name="clock" [size]="18"></app-icon> Ver horas disponibles</button>
            </div>
            <div class="ui-grid">
              <label class="ui-field">Celebración
                <select [(ngModel)]="e.celebrationType">
                  <option value="">Dejar como está</option>
                  <option *ngFor="let c of celebrationOptions" [value]="c.key">{{ c.label }}</option>
                </select>
              </label>
              <label class="ui-field" *ngIf="e.celebrationType && e.celebrationType !== 'NONE'">Homenajeados<input type="number" min="1" [(ngModel)]="e.honorees"></label>
            </div>
            <label class="ui-field">Notas<textarea rows="2" [(ngModel)]="e.notes"></textarea></label>
          </div>
          <div class="ui-sheet-actions">
            <button class="ui-btn soft" (click)="closeSheet()">Cancelar</button>
            <button class="ui-btn" [disabled]="e.busy" (click)="submitEdit(e)">Guardar cambios</button>
          </div>
        </ng-container>
      </div>
    </div>

    <div class="ui-toast" *ngIf="notice" [class.error]="notice.type === 'error'">
      <app-icon [name]="notice.type === 'error' ? 'alert' : 'check'" [size]="18"></app-icon> {{ notice.text }}
    </div>
  `,
  styles: [`
    .muted { color: var(--color-text-secondary); font-size: 14px; }
    .small { font-size: 13px; margin-top: 6px; }
    .tiles { display: grid; grid-template-columns: repeat(4, 1fr); gap: 12px; margin-bottom: 18px; }
    .tile { display: flex; flex-direction: column; align-items: flex-start; padding: 14px 16px; border-radius: 18px; text-align: left;
      background: var(--color-bg-card); border: 1px solid var(--color-border); font-family: inherit; color: inherit;
      strong { font-family: var(--font-display); font-size: 28px; color: var(--color-brown); line-height: 1.05; }
      span { font-size: 14px; color: var(--color-text-secondary); }
      &.alert { background: var(--color-accent-light); border-color: #EBC98A; cursor: pointer; strong { color: #A86A07; } } }
    button.tile { cursor: pointer; }
    @media (max-width: 700px) { .tiles { grid-template-columns: repeat(2, 1fr); } .tile strong { font-size: 24px; } }
    .main-tabs { margin-bottom: 16px; }

    .ui-search { margin-bottom: 10px; }
    .quick { margin-bottom: 14px; }
    .ui-chips.wrap { flex-wrap: wrap; overflow: visible; margin-bottom: 10px; }
    .dates { display: grid; grid-template-columns: repeat(3, 1fr); gap: 10px; margin-bottom: 14px; }
    @media (max-width: 600px) { .dates { grid-template-columns: 1fr 1fr; } }

    .day { margin-bottom: 18px; }
    .day-head { display: flex; align-items: center; gap: 10px; margin-bottom: 10px; }
    .day-name { font-family: var(--font-display); font-size: 19px; font-weight: 700; color: var(--color-brown); }
    .day-line { flex: 1; height: 1px; background: var(--color-border); }
    .day-people { font-size: 13px; color: var(--color-text-secondary); white-space: nowrap; }

    .res { display: flex; gap: 14px; padding: 14px 16px; margin-bottom: 10px; border-radius: 20px; background: var(--color-bg-card);
      border: 1px solid var(--color-border); box-shadow: 0 1px 2px rgba(43,27,16,.04);
      &.vip { border-color: #EBC98A; background: linear-gradient(180deg, #FFF9EE, #fff 70%); }
      &.dim { opacity: .62; } }
    .res-time { flex-shrink: 0; width: 84px; font-family: var(--font-display); font-weight: 700; font-size: 17px; color: var(--color-brown); padding-top: 2px; }
    .res-main { flex: 1; min-width: 0; }
    .res-top { display: flex; align-items: flex-start; justify-content: space-between; gap: 10px; }
    .res-name { min-width: 0; display: flex; flex-direction: column;
      strong { font-size: 17px; color: var(--color-brown); }
      span { font-size: 14px; color: var(--color-text-secondary); margin-top: 2px; } }
    .vip-txt { color: #A86A07; }
    .res-info { display: flex; flex-wrap: wrap; gap: 4px 14px; margin-top: 8px; font-size: 13px; color: var(--color-text-muted); }
    .res-notes { margin-top: 8px; font-size: 14px; background: var(--color-bg-input); padding: 8px 12px; border-radius: 10px; }
    .res-actions { display: flex; flex-wrap: wrap; align-items: center; gap: 8px; margin-top: 12px; }
    .file { cursor: pointer; }
    .link-danger { border: none; background: transparent; color: var(--color-error); font-family: inherit; font-size: 14px;
      font-weight: 600; cursor: pointer; padding: 8px 4px; margin-left: auto; }
    @media (max-width: 600px) {
      .res { flex-direction: column; gap: 4px; padding: 14px; }
      .res-time { width: auto; font-size: 15px; color: var(--color-primary-dark); }
      .res-actions .ui-btn { flex: 1 1 auto; }
      .link-danger { margin-left: 0; width: 100%; text-align: center; }
    }
    .count { text-align: center; color: var(--color-text-muted); font-size: 13px; margin-top: 6px; }

    .avail-head { display: flex; align-items: flex-end; gap: 12px; flex-wrap: wrap; margin-bottom: 14px;
      .ui-field { flex: 1; min-width: 200px; } }
    .slot { padding: 14px 16px; margin-bottom: 10px; border-radius: 18px; background: var(--color-bg-card); border: 1px solid var(--color-border);
      &.closed { background: #FBF3F1; } }
    .slot-top { display: flex; justify-content: space-between; align-items: center; gap: 10px; margin-bottom: 10px; }
    .slot-time { font-family: var(--font-display); font-weight: 700; font-size: 18px; color: var(--color-brown); }
    .bar { height: 12px; border-radius: 6px; background: var(--color-bg-input); overflow: hidden; }
    .fill { height: 100%; border-radius: 6px;
      &.low { background: var(--color-forest); } &.mid { background: var(--color-accent); }
      &.high { background: var(--color-error); } &.off { background: #C9BBAE; } }
    .slot-bottom { display: flex; justify-content: space-between; align-items: center; gap: 10px; flex-wrap: wrap; margin-top: 10px;
      font-size: 14px; color: var(--color-text-secondary); }
    .list-card { padding: 6px 18px; }
    .rule { display: flex; justify-content: space-between; align-items: center; gap: 10px; padding: 12px 0; border-bottom: 1px solid var(--color-border);
      font-size: 15px; &:last-child { border-bottom: none; } }

    .settings .card { margin-bottom: 14px; display: flex; flex-direction: column; gap: 12px; }
    .toggle { display: flex; align-items: center; gap: 12px; font-size: 15px; cursor: pointer;
      input { position: absolute; opacity: 0; width: 0; height: 0; }
      span { flex-shrink: 0; width: 48px; height: 28px; border-radius: 999px; background: #D9CDBF; position: relative; transition: background .15s;
        &::after { content: ''; position: absolute; top: 3px; left: 3px; width: 22px; height: 22px; border-radius: 50%; background: #fff;
          box-shadow: 0 1px 3px rgba(0,0,0,.2); transition: transform .15s; } }
      input:checked + span { background: var(--color-forest); &::after { transform: translateX(20px); } } }
    .save-bar { margin: 4px 0 22px; }
    @media (min-width: 768px) { .save-bar { max-width: 360px; margin-left: auto; } }
    .rule-add { display: grid; grid-template-columns: 1fr 1fr 1fr auto; gap: 10px; align-items: end; }
    @media (max-width: 700px) { .rule-add { grid-template-columns: 1fr 1fr; } }

    .field-label { font-size: 14px; font-weight: 600; color: var(--color-brown); margin-bottom: 6px; }
    .question { font-size: 16px; font-weight: 600; color: var(--color-brown); }
    .warn { display: flex; gap: 8px; align-items: center; margin-top: 12px; padding: 12px; border-radius: 12px;
      background: var(--color-accent-light); color: #8A5806; font-size: 14px; }
    .receipt-loading { display: flex; justify-content: center; padding: 30px; }
    .receipt { display: flex; flex-direction: column; gap: 8px; align-items: flex-start;
      img { width: 100%; max-height: 55vh; object-fit: contain; border-radius: 14px; background: var(--color-bg-input); } }
  `]
})
export class ReservationsComponent implements OnInit, OnDestroy {
  tab: Tab = 'list';
  quick: Quick = 'upcoming';
  showDates = false;
  reservations: Reservation[] = [];
  groups: DayGroup[] = [];
  loaded = false;
  stats: ReservationStats | null = null;
  notice: { type: 'ok' | 'error'; text: string } | null = null;
  private noticeTimer: ReturnType<typeof setTimeout> | null = null;

  readonly quicks: { key: Quick; label: string }[] = [
    { key: 'upcoming', label: 'Próximas' },
    { key: 'review', label: 'Pago por revisar' },
    { key: 'unpaid', label: 'Falta pagar' },
    { key: 'confirmed', label: 'Confirmadas' },
    { key: 'cancelled', label: 'Canceladas' },
    { key: 'all', label: 'Todas' },
  ];
  readonly rejectReasons = [
    'No vemos el dinero en la cuenta',
    'El comprobante no se ve claro',
    'El valor no coincide con la reserva',
    'Es el comprobante de otro pago',
  ];
  readonly cancelReasons = [
    'El cliente avisó que no viene',
    'El cliente pidió cancelar',
    'Reserva repetida',
    'No pagó a tiempo',
  ];
  readonly celebrationOptions: { key: CelebrationType; label: string }[] = [
    { key: 'BIRTHDAY_MALE', label: 'Cumpleaños (hombre)' },
    { key: 'BIRTHDAY_FEMALE', label: 'Cumpleaños (mujer)' },
    { key: 'ANNIVERSARY', label: 'Aniversario' },
    { key: 'GRADUATION', label: 'Grado' },
    { key: 'FIRST_COMMUNION', label: 'Primera comunión' },
    { key: 'NONE', label: 'Ninguna (solo guardar el espacio)' },
  ];
  readonly days = [
    { key: 'MONDAY', label: 'Lunes' }, { key: 'TUESDAY', label: 'Martes' },
    { key: 'WEDNESDAY', label: 'Miércoles' }, { key: 'THURSDAY', label: 'Jueves' },
    { key: 'FRIDAY', label: 'Viernes' }, { key: 'SATURDAY', label: 'Sábado' },
    { key: 'SUNDAY', label: 'Domingo' }
  ];

  // Filtros
  filter: ReservationFilter = { from: this.localIso(new Date()) };
  typeFilter: ReservationType | '' = '';
  query = '';

  // Cupos
  availDate = this.localIso(new Date());
  daySlots: SlotAvailability[] = [];
  blocks: ReservationBlock[] = [];

  // Configuración
  cfg: ReservationSettings | null = null;
  rules: CapacityRule[] = [];
  ruleForm: { dayOfWeek: string; slotTime: string; capacity: number | null } = { dayOfWeek: '', slotTime: '', capacity: null };

  // Ventanas
  sheet: Sheet = null;
  target: Reservation | null = null;
  blockSlot: SlotAvailability | null = null;
  note = '';
  busy = false;
  create: CreateForm | null = null;
  edit: EditForm | null = null;
  receiptViews: ReceiptView[] = [];

  constructor(private api: ApiService, private sanitizer: DomSanitizer) {}

  ngOnInit(): void { this.refreshAll(); }

  ngOnDestroy(): void {
    this.revokeReceiptUrls();
    if (this.noticeTimer) clearTimeout(this.noticeTimer);
  }

  // ── Carga ─────────────────────────────────────────────────────────────

  refreshAll(): void {
    this.load();
    this.loadStats();
    if (this.tab === 'availability') this.loadAvailability();
    if (this.tab === 'settings') this.loadSettings();
  }

  load(): void {
    const statusByQuick: Record<Quick, ReservationStatus[]> = {
      upcoming: ['PENDING', 'PAYMENT_PENDING', 'PAYMENT_RECEIPT_SENT', 'CONFIRMED'],
      review: ['PAYMENT_RECEIPT_SENT'],
      unpaid: ['PENDING', 'PAYMENT_PENDING'],
      confirmed: ['CONFIRMED'],
      cancelled: ['CANCELLED', 'EXPIRED'],
      all: [],
    };
    const f: ReservationFilter = {
      from: this.filter.from || undefined,
      to: this.filter.to || undefined,
      status: statusByQuick[this.quick],
      type: this.typeFilter,
      q: this.query
    };
    this.api.searchReservations(f).subscribe({
      next: res => {
        this.reservations = res.data || [];
        this.groups = this.groupByDay(this.reservations);
        this.loaded = true;
      },
      error: e => { this.loaded = true; this.fail(e); }
    });
  }

  loadStats(): void {
    this.api.getReservationStats().subscribe({ next: res => this.stats = res.data, error: () => this.stats = null });
  }

  setTab(t: Tab): void {
    this.tab = t;
    if (t === 'availability') this.loadAvailability();
    if (t === 'settings') this.loadSettings();
  }

  setQuick(q: Quick): void {
    this.quick = q;
    // Las próximas y las pendientes se miran desde hoy; el resto, en cualquier fecha.
    const today = this.localIso(new Date());
    if (q === 'upcoming') this.filter = { from: today };
    else if (!this.showDates) this.filter = {};
    this.load();
  }

  private groupByDay(list: Reservation[]): DayGroup[] {
    const desc = this.quick === 'cancelled' || this.quick === 'all';
    const sorted = [...list].sort((a, b) => {
      const k = (a.date + (a.time || '')).localeCompare(b.date + (b.time || ''));
      return desc ? -k : k;
    });
    const map = new Map<string, Reservation[]>();
    sorted.forEach(r => map.set(r.date, [...(map.get(r.date) || []), r]));
    return [...map.entries()].map(([date, items]) => ({
      date, items,
      label: this.dayTitle(date),
      people: items.filter(r => r.status !== 'CANCELLED' && r.status !== 'EXPIRED').reduce((s, r) => s + (r.partySize || 0), 0)
    }));
  }

  // ── Acciones ──────────────────────────────────────────────────────────

  canAct(r: Reservation): boolean {
    return r.status === 'PENDING' || r.status === 'PAYMENT_PENDING' || r.status === 'PAYMENT_RECEIPT_SENT';
  }

  askMarkPaid(r: Reservation): void { this.target = r; this.sheet = 'markPaid'; }
  askCancel(r: Reservation): void { this.target = r; this.note = ''; this.sheet = 'cancel'; }

  confirmPaid(r: Reservation): void {
    this.busy = true;
    this.api.confirmReservation(r.id).subscribe({
      next: () => { this.closeSheet(); this.done(`Listo. La reserva de ${r.customerName} quedó confirmada y le avisamos.`); },
      error: e => { this.busy = false; this.fail(e); }
    });
  }

  rejectReceipt(r: Reservation): void {
    const note = this.note.trim();
    if (!note) return;
    this.busy = true;
    this.api.rejectReceipt(r.id, note).subscribe({
      next: () => { this.closeSheet(); this.done(`Le pedimos a ${r.customerName} un nuevo comprobante.`); },
      error: e => { this.busy = false; this.fail(e); }
    });
  }

  cancelReservation(r: Reservation): void {
    this.busy = true;
    this.api.cancelReservation(r.id, this.note.trim()).subscribe({
      next: () => { this.closeSheet(); this.done('Reserva cancelada. El cupo quedó libre.'); },
      error: e => { this.busy = false; this.fail(e); }
    });
  }

  upload(r: Reservation, ev: Event): void {
    const input = ev.target as HTMLInputElement;
    const file = input.files && input.files.length ? input.files[0] : null;
    if (!file) return;
    this.api.uploadReceipt(r.id, file).subscribe({
      next: () => { input.value = ''; this.done('Comprobante guardado. Ahora puedes revisarlo.'); },
      error: e => { input.value = ''; this.fail(e); }
    });
  }

  openReceipts(r: Reservation): void {
    this.revokeReceiptUrls();
    this.target = r;
    this.sheet = 'receipts';
    this.api.getReceipts(r.id).subscribe({
      next: res => (res.data || []).forEach(rc => {
        this.api.getReceiptFile(r.id, rc.id).subscribe({
          next: blob => {
            const url = URL.createObjectURL(blob);
            this.receiptViews.push({ receipt: rc, isImage: (rc.mimeType || blob.type || '').startsWith('image/'),
              url, safeUrl: this.sanitizer.bypassSecurityTrustUrl(url) });
          },
          error: e => this.fail(e)
        });
      }),
      error: e => this.fail(e)
    });
  }

  closeSheet(): void {
    this.sheet = null;
    this.target = null;
    this.blockSlot = null;
    this.note = '';
    this.busy = false;
    this.create = null;
    this.edit = null;
    this.revokeReceiptUrls();
  }

  private revokeReceiptUrls(): void {
    this.receiptViews.forEach(v => URL.revokeObjectURL(v.url));
    this.receiptViews = [];
  }

  // ── Crear ─────────────────────────────────────────────────────────────

  openCreate(): void {
    this.create = {
      customerName: '', phoneNumber: '', receiptPhone: '', type: 'NORMAL', date: '', time: '', partySize: 2,
      celebrationType: '', honorees: null, notes: '', status: 'PAYMENT_PENDING', slots: [], busy: false, key: this.newKey()
    };
    this.sheet = 'create';
  }

  submitCreate(f: CreateForm): void {
    const missing = [
      !f.customerName.trim() && 'el nombre', !f.phoneNumber.trim() && 'el celular', !f.date && 'el día',
      !f.partySize && 'las personas', !f.time && 'la hora'
    ].filter(Boolean);
    if (missing.length) { this.error('Falta ' + missing.join(', ') + '.'); return; }
    f.busy = true;
    this.api.createReservation({
      customerName: f.customerName.trim(),
      phoneNumber: f.phoneNumber.replace(/\s/g, ''),
      receiptPhone: f.receiptPhone.trim() || undefined,
      reservationType: f.type,
      date: f.date,
      time: this.hhmm(f.time),
      partySize: Number(f.partySize),
      celebrationType: f.celebrationType || undefined,
      honorees: f.celebrationType && f.celebrationType !== 'NONE' ? Number(f.honorees || 1) : undefined,
      notes: f.notes.trim() || undefined,
      status: f.status
    }, f.key).subscribe({
      next: res => { this.closeSheet(); this.done('Reserva #' + res.data.reservationNumber + ' creada'); },
      error: e => { f.busy = false; this.fail(e); }
    });
  }

  // ── Cambiar ───────────────────────────────────────────────────────────

  openEdit(r: Reservation): void {
    this.edit = {
      r, customerName: r.customerName, notes: r.notes ?? '', date: r.date, time: this.hhmm(r.time),
      partySize: r.partySize, type: r.reservationType, celebrationType: '', honorees: r.honorees ?? null,
      slots: [], busy: false
    };
    this.sheet = 'edit';
  }

  submitEdit(e: EditForm): void {
    const name = (e.customerName || '').trim();
    if (!name) { this.error('El nombre del cliente no puede quedar vacío.'); return; }
    const patch: {
      customerName?: string; notes?: string; date?: string; time?: string; partySize?: number;
      reservationType?: ReservationType; celebrationType?: CelebrationType; honorees?: number;
    } = {};
    if (name !== e.r.customerName) patch.customerName = name;
    if ((e.notes || '').trim() !== (e.r.notes ?? '').trim()) patch.notes = (e.notes || '').trim();
    if (e.date && e.date !== e.r.date) patch.date = e.date;
    if (e.time && this.hhmm(e.time) !== this.hhmm(e.r.time)) patch.time = this.hhmm(e.time);
    if (Number(e.partySize) !== e.r.partySize) patch.partySize = Number(e.partySize);
    if (e.type !== e.r.reservationType) patch.reservationType = e.type;
    if (e.celebrationType && (e.celebrationType !== (e.r.celebrationType ?? '')
        || Number(e.honorees || 0) !== Number(e.r.honorees || 0))) {
      patch.celebrationType = e.celebrationType;
      patch.honorees = e.celebrationType === 'NONE' ? 0 : Number(e.honorees || 1);
    }
    if (Object.keys(patch).length === 0) { this.error('No cambiaste nada.'); return; }
    e.busy = true;
    this.api.updateReservation(e.r.id, patch).subscribe({
      next: () => { this.closeSheet(); this.done('Reserva #' + e.r.reservationNumber + ' actualizada'); },
      error: err => { e.busy = false; this.fail(err); }
    });
  }

  /** Horas con cupo real según el servidor. */
  loadSlots(target: 'create' | 'edit'): void {
    const f = target === 'create' ? this.create : this.edit;
    if (!f) return;
    if (!f.date || !Number(f.partySize)) { this.error('Primero elige el día y cuántas personas.'); return; }
    this.api.getAvailableSlots(f.date, f.type, Number(f.partySize)).subscribe({
      next: res => {
        f.slots = (res.data || []).map(t => this.hhmm(t));
        if (!f.slots.length) this.error('Ese día no hay horas libres para ese grupo.');
      },
      error: e => this.fail(e)
    });
  }

  // ── Cupos y cierres ───────────────────────────────────────────────────

  loadAvailability(): void {
    if (!this.availDate) return;
    this.api.getDayAvailability(this.availDate).subscribe({
      next: res => this.daySlots = res.data || [],
      error: e => { this.daySlots = []; this.fail(e); }
    });
    this.api.getReservationBlocks(this.localIso(new Date())).subscribe({
      next: res => this.blocks = res.data || [],
      error: () => this.blocks = []
    });
  }

  pct(s: SlotAvailability): number {
    if (s.blocked || s.normal.capacity <= 0) return 0;
    return Math.min(100, Math.round((s.normal.reserved * 100) / s.normal.capacity));
  }

  barClass(s: SlotAvailability): string {
    if (s.blocked || s.passed) return 'off';
    const p = this.pct(s);
    return p >= 90 ? 'high' : p >= 60 ? 'mid' : 'low';
  }

  askBlock(s: SlotAvailability | null): void {
    this.blockSlot = s;
    this.note = '';
    this.sheet = 'block';
  }

  confirmBlock(): void {
    this.busy = true;
    const s = this.blockSlot;
    this.api.addReservationBlock({ date: this.availDate, slotTime: s ? this.hhmm(s.time) : null, reason: this.note.trim() || null }).subscribe({
      next: () => { this.closeSheet(); this.notify(s ? 'Horario cerrado' : 'Día cerrado'); this.loadAvailability(); },
      error: e => { this.busy = false; this.fail(e); }
    });
  }

  unblockSlot(s: SlotAvailability): void {
    const t = this.hhmm(s.time);
    const b = this.blocks.find(x => x.date === this.availDate && (!x.slotTime || this.hhmm(x.slotTime) === t));
    if (!b) { this.error('No encontré el cierre. Míralo en la lista de abajo.'); return; }
    this.deleteBlock(b);
  }

  deleteBlock(b: ReservationBlock): void {
    this.api.deleteReservationBlock(b.id).subscribe({
      next: () => { this.notify('Listo, quedó abierto'); this.loadAvailability(); },
      error: e => this.fail(e)
    });
  }

  // ── Configuración ─────────────────────────────────────────────────────

  loadSettings(): void {
    this.api.getReservationSettings().subscribe({
      next: res => {
        const s = res.data;
        this.cfg = { ...s, operatingDays: [...(s.operatingDays || [])],
          reservationStartTime: this.hhmm(s.reservationStartTime), reservationEndTime: this.hhmm(s.reservationEndTime) };
      },
      error: e => this.fail(e)
    });
    this.api.getCapacityRules().subscribe({ next: res => this.rules = res.data || [], error: () => this.rules = [] });
  }

  toggleDay(c: ReservationSettings, key: string): void {
    const i = c.operatingDays.indexOf(key);
    if (i >= 0) c.operatingDays.splice(i, 1); else c.operatingDays.push(key);
  }

  saveSettings(c: ReservationSettings): void {
    this.api.updateReservationSettings({ ...c,
      reservationStartTime: this.hhmm(c.reservationStartTime), reservationEndTime: this.hhmm(c.reservationEndTime) }).subscribe({
      next: () => { this.notify('Cambios guardados'); this.loadSettings(); },
      error: e => this.fail(e)
    });
  }

  addRule(): void {
    if (this.ruleForm.capacity === null || this.ruleForm.capacity < 0) { this.error('Escribe cuántas personas caben.'); return; }
    this.api.addCapacityRule({
      dayOfWeek: this.ruleForm.dayOfWeek || null,
      slotTime: this.ruleForm.slotTime ? this.hhmm(this.ruleForm.slotTime) : null,
      capacity: Number(this.ruleForm.capacity)
    }).subscribe({
      next: () => { this.ruleForm = { dayOfWeek: '', slotTime: '', capacity: null }; this.notify('Cupo especial agregado'); this.loadSettings(); },
      error: e => this.fail(e)
    });
  }

  deleteRule(r: CapacityRule): void {
    this.api.deleteCapacityRule(r.id).subscribe({
      next: () => { this.notify('Cupo especial quitado'); this.loadSettings(); },
      error: e => this.fail(e)
    });
  }

  dayLabel(key?: string | null): string {
    if (!key) return 'Todos los días';
    return this.days.find(d => d.key === key)?.label || key;
  }

  // ── Textos ────────────────────────────────────────────────────────────

  trackById(_: number, r: Reservation): string { return r.id; }

  statusText(r: Reservation): string {
    switch (r.status) {
      case 'CONFIRMED': return r.totalPrice > 0 ? 'Pagada' : 'Confirmada';
      case 'PAYMENT_RECEIPT_SENT': return 'Revisar pago';
      case 'CANCELLED': return 'Cancelada';
      case 'EXPIRED': return 'Venció sin pago';
      default: return 'Falta pagar';
    }
  }

  pillClass(r: Reservation): string {
    switch (r.status) {
      case 'CONFIRMED': return 'ok';
      case 'PAYMENT_RECEIPT_SENT': return 'pay';
      case 'CANCELLED': case 'EXPIRED': return 'off';
      default: return 'wait';
    }
  }

  isCelebration(c: CelebrationType | null | undefined): boolean { return !!c && c !== 'NONE'; }

  celebrationShort(c: CelebrationType | null | undefined): string {
    switch (c) {
      case 'BIRTHDAY': case 'BIRTHDAY_MALE': case 'BIRTHDAY_FEMALE': return 'Cumpleaños 🎂';
      case 'ANNIVERSARY': return 'Aniversario';
      case 'GRADUATION': return 'Grado';
      case 'FIRST_COMMUNION': return 'Primera comunión';
      default: return '';
    }
  }

  waLink(phone: string | null | undefined): string | null {
    const d = (phone || '').replace(/\D/g, '');
    const local = d.length === 12 && d.startsWith('57') ? d.substring(2) : d;
    return local.length === 10 && local.startsWith('3') ? `https://wa.me/57${local}` : null;
  }

  money(v: number | null | undefined): string {
    return v ? '$' + Math.round(v).toLocaleString('es-CO') : 'Sin costo';
  }

  /** "Hoy · sábado 19 de diciembre", "Mañana · …". */
  dayTitle(d: string): string {
    const date = new Date(d + 'T00:00:00');
    const today = new Date(); today.setHours(0, 0, 0, 0);
    const diff = Math.round((date.getTime() - today.getTime()) / 86400000);
    const s = date.toLocaleDateString('es-CO', { weekday: 'long', day: 'numeric', month: 'long' });
    const nice = s.charAt(0).toUpperCase() + s.slice(1);
    return diff === 0 ? 'Hoy · ' + s : diff === 1 ? 'Mañana · ' + s : nice;
  }

  fmtDate(d: string | null | undefined): string {
    if (!d) return '';
    return new Date(d + 'T00:00:00').toLocaleDateString('es-CO', { weekday: 'long', day: 'numeric', month: 'long' });
  }

  fmtTime(t: string | null | undefined): string {
    if (!t) return '';
    const [h, m] = t.split(':').map(Number);
    const h12 = h % 12 === 0 ? 12 : h % 12;
    return `${h12}:${String(m || 0).padStart(2, '0')} ${h < 12 ? 'a. m.' : 'p. m.'}`;
  }

  hhmm(t: string | null | undefined): string { return t ? t.substring(0, 5) : ''; }

  private localIso(d: Date): string {
    return d.getFullYear() + '-' + String(d.getMonth() + 1).padStart(2, '0') + '-' + String(d.getDate()).padStart(2, '0');
  }

  private newKey(): string {
    const c = (globalThis as { crypto?: Crypto }).crypto;
    return c && 'randomUUID' in c ? c.randomUUID() : 'k-' + Date.now() + '-' + Math.random().toString(36).slice(2);
  }

  private done(text: string): void {
    this.notify(text);
    this.load();
    this.loadStats();
    if (this.tab === 'availability') this.loadAvailability();
  }

  private notify(text: string): void { this.showNotice({ type: 'ok', text }); }
  private error(text: string): void { this.showNotice({ type: 'error', text }); }

  private fail(e: unknown): void {
    const err = e as { error?: { message?: string }; message?: string };
    this.error(err?.error?.message || 'Algo salió mal. Intenta de nuevo.');
  }

  private showNotice(n: { type: 'ok' | 'error'; text: string }): void {
    this.notice = n;
    if (this.noticeTimer) clearTimeout(this.noticeTimer);
    this.noticeTimer = setTimeout(() => this.notice = null, 5000);
  }
}

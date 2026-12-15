import { Injectable } from '@angular/core';
import { RxStomp } from '@stomp/rx-stomp';
import { Observable, EMPTY } from 'rxjs';
import { catchError } from 'rxjs/operators';
import { environment } from '@env/environment';
import { WsConversationEvent, WsMessageEvent, WsSessionEvent } from '../models/models';

@Injectable({ providedIn: 'root' })
export class WebSocketService {
  private rxStomp = new RxStomp();
  private connected = false;

  connect(token: string): void {
    if (this.connected) return;

    const wsBase = environment.wsUrl.replace(/^http/, 'ws');

    this.rxStomp.configure({
      brokerURL: wsBase,
      connectHeaders: { Authorization: `Bearer ${token}` },
      heartbeatIncoming: 20000,
      heartbeatOutgoing: 20000,
      reconnectDelay: 3000,
    });

    this.rxStomp.activate();
    this.connected = true;
    this.watchAppLifecycle();
  }

  private lifecycleWatched = false;
  private hiddenAt = 0;

  /**
   * En el celular, al bloquear la pantalla o cambiar de wifi a datos, la conexión en vivo muere sin
   * avisar y el panel se queda con datos viejos. Al volver: se reconecta, y si estuvo un buen rato
   * en segundo plano se recarga la pantalla (solo si no hay nada escrito a medias).
   */
  private watchAppLifecycle(): void {
    if (this.lifecycleWatched || typeof document === 'undefined') return;
    this.lifecycleWatched = true;

    const reconnect = () => {
      if (!this.connected) return;
      if (!this.rxStomp.connected()) {
        this.rxStomp.deactivate().finally(() => this.rxStomp.activate());
      }
    };

    document.addEventListener('visibilitychange', () => {
      if (document.visibilityState === 'hidden') {
        this.hiddenAt = Date.now();
        return;
      }
      const away = this.hiddenAt ? Date.now() - this.hiddenAt : 0;
      this.hiddenAt = 0;
      if (away > 2 * 60 * 1000 && this.connected && !this.hasUnsavedText()) {
        window.location.reload();
        return;
      }
      reconnect();
    });
    window.addEventListener('online', reconnect);
  }

  private hasUnsavedText(): boolean {
    const fields = Array.from(document.querySelectorAll('textarea, input:not([type]), input[type="text"], input[type="search"]'));
    return fields.some(f => ((f as HTMLInputElement).value || '').trim().length > 0
      && !(f as HTMLInputElement).readOnly && (f as HTMLInputElement).type !== 'search');
  }

  disconnect(): void {
    this.rxStomp.deactivate();
    this.connected = false;
  }

  /** Nuevos mensajes entrantes/salientes */
  onNewMessage(): Observable<WsMessageEvent> {
    return new Observable(observer => {
      const sub = this.rxStomp.watch('/topic/messages').pipe(
        catchError(() => EMPTY)
      ).subscribe(msg => {
        observer.next(JSON.parse(msg.body) as WsMessageEvent);
      });
      return () => sub.unsubscribe();
    });
  }

  /** Cambios en conversaciones */
  onConversationUpdate(): Observable<WsConversationEvent> {
    return new Observable(observer => {
      const sub = this.rxStomp.watch('/topic/conversations').pipe(
        catchError(() => EMPTY)
      ).subscribe(msg => {
        observer.next(JSON.parse(msg.body) as WsConversationEvent);
      });
      return () => sub.unsubscribe();
    });
  }

  /** Cambios de estado de sesión WhatsApp */
  onSessionStatus(): Observable<WsSessionEvent> {
    return new Observable(observer => {
      const sub = this.rxStomp.watch('/topic/session').pipe(
        catchError(() => EMPTY)
      ).subscribe(msg => {
        observer.next(JSON.parse(msg.body) as WsSessionEvent);
      });
      return () => sub.unsubscribe();
    });
  }
}

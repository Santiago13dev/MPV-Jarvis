package com.whatsappmvp.application.service;

import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Una fila por contacto: los mensajes de un mismo número se procesan UNO DETRÁS DE OTRO y en el
 * orden en que llegaron; los de contactos distintos, en paralelo.
 *
 * Reemplaza el "new Thread() por mensaje" del webhook más el candado por teléfono, que se soltaba
 * antes de tiempo: con 3 mensajes seguidos ("hola", "quiero reservar", "para 4") dos podían
 * procesarse a la vez o en otro orden y desordenar el flujo de reservas.
 *
 * Los hilos son limitados (un pico de mensajes no crea cientos de hilos).
 */
@Slf4j
@Component
public class PerContactTaskQueue {

    static final int THREADS = 32;

    private final ExecutorService pool;
    private final ConcurrentHashMap<String, CompletableFuture<Void>> tails = new ConcurrentHashMap<>();

    public PerContactTaskQueue() {
        AtomicInteger counter = new AtomicInteger();
        this.pool = new ThreadPoolExecutor(THREADS, THREADS, 60, TimeUnit.SECONDS, new LinkedBlockingQueue<>(),
                runnable -> {
                    Thread thread = new Thread(runnable, "msg-" + counter.incrementAndGet());
                    thread.setDaemon(true);
                    return thread;
                });
    }

    /** Encola la tarea detrás de las anteriores del mismo contacto. */
    public CompletableFuture<Void> submit(String contactKey, Runnable task) {
        String key = contactKey == null ? "" : contactKey;
        CompletableFuture<Void> next = tails.compute(key, (k, tail) -> {
            CompletableFuture<Void> previous = tail == null ? CompletableFuture.completedFuture(null) : tail;
            // handle(): un error en la tarea anterior no bloquea las siguientes.
            return previous.handle((ignored, error) -> null).thenRunAsync(() -> {
                try {
                    task.run();
                } catch (Exception e) {
                    log.error("[Queue] Falló la tarea del contacto {}: {}", k, e.getMessage(), e);
                }
            }, pool);
        });
        // Fuera de compute(): si ya terminó, se limpia la fila (solo si nadie encoló otra detrás).
        next.whenComplete((ignored, error) -> tails.remove(key, next));
        return next;
    }

    /** Contactos con mensajes en proceso o en espera (para métricas y pruebas). */
    public int activeContacts() {
        return tails.size();
    }

    @PreDestroy
    void shutdown() {
        pool.shutdown();
    }
}

package com.whatsappmvp.application.service;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/** Los mensajes de un mismo cliente se procesan en orden y nunca a la vez; los de distintos, en paralelo. */
class PerContactTaskQueueTest {

    private final PerContactTaskQueue queue = new PerContactTaskQueue();

    @AfterEach
    void tearDown() {
        queue.shutdown();
    }

    @Test
    void mismoContactoEnOrdenYUnoALaVez() throws Exception {
        List<Integer> order = new CopyOnWriteArrayList<>();
        AtomicInteger running = new AtomicInteger();
        AtomicInteger maxRunning = new AtomicInteger();
        CompletableFuture<Void> last = null;
        for (int i = 0; i < 20; i++) {
            int n = i;
            last = queue.submit("573001112233", () -> {
                maxRunning.accumulateAndGet(running.incrementAndGet(), Math::max);
                sleep(n % 3 == 0 ? 15 : 2); // duraciones distintas: sin fila, el orden se rompería
                order.add(n);
                running.decrementAndGet();
            });
        }
        last.get(5, TimeUnit.SECONDS);
        assertThat(order).containsExactlyElementsOf(java.util.stream.IntStream.range(0, 20).boxed().toList());
        assertThat(maxRunning.get()).isEqualTo(1);
    }

    @Test
    void contactosDistintosEnParalelo() throws Exception {
        CountDownLatch bothStarted = new CountDownLatch(2);
        CountDownLatch release = new CountDownLatch(1);
        CompletableFuture<Void> a = queue.submit("A", () -> { bothStarted.countDown(); await(release); });
        CompletableFuture<Void> b = queue.submit("B", () -> { bothStarted.countDown(); await(release); });
        assertThat(bothStarted.await(2, TimeUnit.SECONDS)).isTrue();
        release.countDown();
        CompletableFuture.allOf(a, b).get(2, TimeUnit.SECONDS);
    }

    @Test
    void unErrorNoBloqueaLosSiguientesYLaFilaSeLimpia() throws Exception {
        queue.submit("C", () -> { throw new IllegalStateException("falló"); });
        AtomicInteger ran = new AtomicInteger();
        queue.submit("C", ran::incrementAndGet).get(2, TimeUnit.SECONDS);
        assertThat(ran.get()).isEqualTo(1);
        long deadline = System.currentTimeMillis() + 2_000;
        while (queue.activeContacts() > 0 && System.currentTimeMillis() < deadline) sleep(5);
        assertThat(queue.activeContacts()).isZero();
    }

    private static void sleep(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }

    private static void await(CountDownLatch latch) {
        try { latch.await(2, TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }
}

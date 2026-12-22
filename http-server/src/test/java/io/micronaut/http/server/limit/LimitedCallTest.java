package io.micronaut.http.server.limit;

import io.micronaut.http.HttpMethod;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.filter.FilterContinuation;
import io.micronaut.http.simple.SimpleHttpRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LimitedCallTest {

    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();
    private final ExecutorService completions = Executors.newCachedThreadPool();

    @AfterEach
    void stop() {
        scheduler.shutdownNow();
        completions.shutdownNow();
    }

    @Test
    void cancelledWaitingCallLeavesTheQueue() throws Exception {
        ConcurrencyLimiter limiter = new ConcurrencyLimiter("test", 1, Duration.ofSeconds(30), () -> scheduler, completions);
        ConcurrencyLimiterRegistry.Limit limit = new ConcurrencyLimiterRegistry.Limit(limiter, null, null);
        ConcurrencyLimiter.Permit held = limiter.acquire(LimitedCall.class).join();
        assertNotNull(held);
        AtomicInteger routes = new AtomicInteger();
        CompletableFuture<HttpResponse<?>> response = LimitedCall.proceed(limit, request(), continuation(routes));
        assertEquals(1, limiter.snapshot().waiting());
        response.cancel(false);
        assertEquals(0, limiter.snapshot().waiting());
        limiter.release(held);
        assertTrue(limiter.awaitIdle(Duration.ofSeconds(5)).get(5, TimeUnit.SECONDS), limiter::toString);
        assertEquals(0, routes.get());
    }

    @Test
    void permitIsReleasedWhenTheCallIsCancelledDuringTheHandOver() throws Exception {
        ConcurrencyLimiter limiter = new ConcurrencyLimiter("test", 1, Duration.ofSeconds(30), () -> scheduler, completions);
        ConcurrencyLimiterRegistry.Limit limit = new ConcurrencyLimiterRegistry.Limit(limiter, null, null);
        ExecutorService workers = Executors.newFixedThreadPool(2);
        try {
            for (int i = 0; i < 500; i++) {
                ConcurrencyLimiter.Permit held = limiter.acquire(LimitedCall.class).join();
                assertNotNull(held);
                CompletableFuture<HttpResponse<?>> response = LimitedCall.proceed(limit, request(), continuation(new AtomicInteger()));
                assertFalse(response.isDone());
                // the caller cancels the response while the permit is handed over to it
                CompletableFuture<?> cancel = CompletableFuture.runAsync(() -> response.cancel(false), workers);
                CompletableFuture<?> release = CompletableFuture.runAsync(() -> limiter.release(held), workers);
                CompletableFuture.allOf(cancel, release).get(5, TimeUnit.SECONDS);
                assertTrue(limiter.awaitIdle(Duration.ofSeconds(5)).get(5, TimeUnit.SECONDS), "iteration " + i + ": " + limiter);
                // a later request gets the permit
                ConcurrencyLimiter.Permit next = limiter.acquire(LimitedCall.class).getNow(null);
                assertNotNull(next, "iteration " + i);
                limiter.release(next);
            }
        } finally {
            workers.shutdownNow();
        }
    }

    @Test
    void cancellationWhileTheDownstreamStartsCancelsIt() throws Exception {
        ConcurrencyLimiter limiter = new ConcurrencyLimiter("test", 1, Duration.ofSeconds(30), () -> scheduler, completions);
        ConcurrencyLimiterRegistry.Limit limit = new ConcurrencyLimiterRegistry.Limit(limiter, null, null);
        ConcurrencyLimiter.Permit held = limiter.acquire(LimitedCall.class).join();
        assertNotNull(held);
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch resume = new CountDownLatch(1);
        CompletableFuture<HttpResponse<?>> downstream = new CompletableFuture<>();
        // a downstream that pauses before it returns its pending response, e.g. a route that is still running
        FilterContinuation<CompletableFuture<HttpResponse<?>>> continuation = new FilterContinuation<>() {
            @Override
            public FilterContinuation<CompletableFuture<HttpResponse<?>>> request(HttpRequest<?> request) {
                return this;
            }

            @Override
            public CompletableFuture<HttpResponse<?>> proceed() {
                started.countDown();
                try {
                    resume.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return downstream;
            }
        };
        CompletableFuture<HttpResponse<?>> response = LimitedCall.proceed(limit, request(), continuation);
        // the permit is handed over on the releasing thread, which starts the downstream
        CompletableFuture<Void> release = CompletableFuture.runAsync(() -> limiter.release(held), completions);
        try {
            assertTrue(started.await(5, TimeUnit.SECONDS));
            response.cancel(false);
        } finally {
            resume.countDown();
        }
        release.get(5, TimeUnit.SECONDS);
        assertTrue(downstream.isCancelled(), "the downstream keeps running");
        assertTrue(limiter.awaitIdle(Duration.ofSeconds(5)).get(5, TimeUnit.SECONDS), limiter::toString);
    }

    private static HttpRequest<?> request() {
        return new SimpleHttpRequest<>(HttpMethod.GET, "/", null);
    }

    private static FilterContinuation<CompletableFuture<HttpResponse<?>>> continuation(AtomicInteger routes) {
        return new FilterContinuation<>() {
            @Override
            public FilterContinuation<CompletableFuture<HttpResponse<?>>> request(HttpRequest<?> request) {
                return this;
            }

            @Override
            public CompletableFuture<HttpResponse<?>> proceed() {
                routes.incrementAndGet();
                return CompletableFuture.completedFuture(null);
            }
        };
    }
}

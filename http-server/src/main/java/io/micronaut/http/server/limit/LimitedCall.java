/*
 * Copyright 2017-2026 original authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.micronaut.http.server.limit;

import io.micronaut.core.annotation.Internal;
import io.micronaut.core.propagation.PropagatedContext;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpRequestWrapper;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.ServerHttpRequest;
import io.micronaut.http.filter.FilterContinuation;
import io.micronaut.http.server.ResponseWriteObserver;
import io.micronaut.web.router.websocket.WebSocketUpgradeCondition;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/**
 * Runs the rest of a request with a permit of a limit.
 */
@Internal
public final class LimitedCall {

    private static final Logger LOG = LoggerFactory.getLogger(LimitedCall.class);

    private LimitedCall() {
    }

    /**
     * Take a permit of the limit, then proceed, or fail with a
     * {@link ConcurrencyLimitExceededException} if the limit is full. The permit is released once
     * the downstream is done and the response is done, see {@link ConcurrencyLimit}.
     *
     * @param limit The limit
     * @param request The request
     * @param continuation The continuation of the filter
     * @return The response
     */
    static CompletableFuture<HttpResponse<?>> proceed(ConcurrencyLimiterRegistry.Limit limit,
                                                      HttpRequest<?> request,
                                                      FilterContinuation<CompletableFuture<HttpResponse<?>>> continuation) {
        ConcurrencyLimitKeyResolver keyResolver = limit.keyResolver();
        Object key = keyResolver == null ? LimitedCall.class : keyResolver.resolveKey(request);
        CompletableFuture<ConcurrencyLimiter.@Nullable Permit> acquired = limit.limiter().acquire(key);
        if (acquired.isDone()) {
            return proceed(limit, request, continuation, acquired.join());
        }
        // a waiting request that its client abandons leaves the queue, rather than running the
        // route for nobody once it gets a permit. The server request may be wrapped by a filter
        ServerHttpRequest<?> serverRequest = serverRequest(request);
        Runnable removeAbandoned = serverRequest == null
            ? null
            : serverRequest.whenAbandoned(() -> acquired.completeExceptionally(new WaitAbandoned()));
        if (removeAbandoned != null) {
            acquired.whenComplete((permit, failure) -> removeAbandoned.run());
        }
        // a waiting request proceeds on the thread that releases the permit, or of the timer
        PropagatedContext propagatedContext = PropagatedContext.getOrEmpty();
        CompletableFuture<HttpResponse<?>> response = new CompletableFuture<>();
        acquired.whenComplete((permit, failure) -> {
            if (failure != null) {
                response.completeExceptionally(failure);
            } else if (response.isDone()) {
                // the caller cancelled the response while the permit was handed over: the
                // route does not run, so the permit is not used
                if (permit != null) {
                    limit.limiter().release(permit);
                }
            } else {
                CompletableFuture<HttpResponse<?>> proceeded;
                try {
                    proceeded = propagatedContext.propagate(() -> proceed(limit, request, continuation, permit));
                } catch (Throwable e) {
                    proceeded = CompletableFuture.failedFuture(e);
                }
                proceeded.whenComplete((r, f) -> {
                    if (f != null) {
                        response.completeExceptionally(f);
                    } else {
                        response.complete(r);
                    }
                });
                // the caller may cancel the response while the downstream starts, before it
                // could reach the downstream: carry the cancellation over, which cancels the
                // downstream and releases the permit once it is done
                CompletableFuture<HttpResponse<?>> downstream = proceeded;
                response.whenComplete((r, f) -> {
                    if (f != null) {
                        downstream.cancel(false);
                    }
                });
            }
        });
        // a response that the caller cancels, e.g. the filter runner, leaves the queue: the
        // waiter is dropped, or the permit it was handed meanwhile is released above
        response.whenComplete((r, failure) -> {
            if (failure != null) {
                acquired.completeExceptionally(new WaitAbandoned());
            }
        });
        return response;
    }

    private static @Nullable ServerHttpRequest<?> serverRequest(HttpRequest<?> request) {
        for (HttpRequest<?> layer : HttpRequestWrapper.unwrap(request)) {
            if (layer instanceof ServerHttpRequest<?> serverRequest) {
                return serverRequest;
            }
        }
        return null;
    }

    private static CompletableFuture<HttpResponse<?>> proceed(ConcurrencyLimiterRegistry.Limit limit,
                                                              HttpRequest<?> request,
                                                              FilterContinuation<CompletableFuture<HttpResponse<?>>> continuation,
                                                              ConcurrencyLimiter.@Nullable Permit permit) {
        ConcurrencyLimiter limiter = limit.limiter();
        if (permit == null) {
            LOG.trace("Rejecting {} {}: concurrency limit {} is full", request.getMethodName(), request.getPath(), limiter.getName());
            return CompletableFuture.failedFuture(new ConcurrencyLimitExceededException(limiter, limit.retryAfter()));
        }
        Release release = new Release(limiter, permit);
        // the response callback also runs when the client goes away while the route still runs,
        // which keeps the permit until the downstream is done as well
        if (!whenResponseWritten(request, failure -> release.run())) {
            // no response callbacks: release once the downstream is done
            release.run();
        }
        CompletableFuture<HttpResponse<?>> response;
        try {
            response = continuation.proceed();
        } catch (Throwable e) {
            release.run();
            return CompletableFuture.failedFuture(e);
        }
        response.whenComplete((r, failure) -> release.run());
        return response;
    }

    /**
     * Run a callback once the response is written. For a WebSocket upgrade, it runs once the
     * handshake response is written, so that a long-lived session holds no permit, while a
     * rejected upgrade is answered, and tracked, like any other request.
     *
     * @param request The request
     * @param callback The callback
     * @return Whether the callback was registered
     */
    private static boolean whenResponseWritten(HttpRequest<?> request, Consumer<@Nullable Throwable> callback) {
        // the server request, also through the wrappers of the filters, e.g. one that rewrote the URI
        for (HttpRequest<?> layer : HttpRequestWrapper.unwrap(request)) {
            if (layer instanceof ResponseWriteObserver observer) {
                return observer.whenResponseWritten(callback);
            }
        }
        // the response of an upgraded request is completed when the session ends
        ServerHttpRequest<?> serverRequest = serverRequest(request);
        return !WebSocketUpgradeCondition.INSTANCE.test(request)
            && serverRequest != null
            && serverRequest.whenResponseCompleted(callback);
    }

    /**
     * Whether the error is the abandonment of a request that waited for a permit: an expected
     * outcome, which the server does not log as an error.
     *
     * @param error The error
     * @return Whether the client went away while the request waited for a permit
     */
    @Internal
    public static boolean isAbandonment(Throwable error) {
        return error instanceof WaitAbandoned || error.getCause() instanceof WaitAbandoned;
    }

    /**
     * The request was abandoned while it waited for a permit: an expected outcome, without a stack trace.
     */
    private static final class WaitAbandoned extends RuntimeException {
        WaitAbandoned() {
            super("The request was abandoned while it waited for a concurrency limit permit", null, false, false);
        }
    }

    /**
     * Releases the permit on the second call: once the downstream and the response are done.
     */
    private static final class Release extends AtomicInteger implements Runnable {
        private final ConcurrencyLimiter limiter;
        private final ConcurrencyLimiter.Permit permit;

        Release(ConcurrencyLimiter limiter, ConcurrencyLimiter.Permit permit) {
            super(2);
            this.limiter = limiter;
            this.permit = permit;
        }

        @Override
        public void run() {
            if (decrementAndGet() == 0) {
                limiter.release(permit);
            }
        }
    }
}

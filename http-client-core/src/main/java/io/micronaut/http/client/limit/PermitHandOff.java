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
package io.micronaut.http.client.limit;

import io.micronaut.core.annotation.Internal;
import io.micronaut.core.execution.DelayedExecutionFlow;
import io.micronaut.core.execution.ExecutionFlow;
import io.micronaut.discovery.ServiceInstance;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.client.HttpClientConfiguration;
import io.micronaut.http.client.ServiceHttpClientConfiguration;
import io.micronaut.http.client.exceptions.ConcurrencyLimitExceededException;
import io.micronaut.http.client.loadbalance.LoadBalancerSelection;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.URI;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;

/**
 * Hands a permit of the concurrency limit over to the selection of an instance by the load
 * balancer, or gives it back when the exchange is cancelled first.
 *
 * @author Denis Stepanov
 * @since 5.3.0
 */
@Internal
public final class PermitHandOff {

    /**
     * Request attribute that lets an exchange bypass the
     * {@link io.micronaut.http.client.ServiceHttpClientConfiguration#getMaxConcurrentRequests() concurrency limit}
     * of its service, e.g. the health check probes, which must not be rejected when the service
     * is busy.
     */
    public static final String NO_CONCURRENCY_LIMIT = "micronaut.http.client.no-concurrency-limit";

    /**
     * The service id of a selection that carries a permit to a redirect or a rewritten origin.
     */
    public static final String REDIRECT_TARGET = "redirect";

    private static final Logger LOG = LoggerFactory.getLogger(PermitHandOff.class);

    private PermitHandOff() {
    }

    /**
     * The limiter of a client of a service: that of the service, whatever the configuration the
     * client was created with. A service that disables its limit also disables that of the
     * configuration, which is logged at INFO since a property or an environment variable then
     * removes a limit that may have been set in code.
     *
     * @param service       The configuration of the service of the client
     * @param configuration The configuration the client was created with
     * @return The limiter of the service, or {@code null} if its limit is disabled
     */
    public static @Nullable ClientConcurrencyLimiter serviceLimiter(ServiceHttpClientConfiguration service,
                                                                    HttpClientConfiguration configuration) {
        ClientConcurrencyLimiter limiter = service.getConcurrencyLimiter();
        if (limiter == null) {
            ClientConcurrencyLimiter disabled = configuration.getConcurrencyLimiter();
            if (disabled != null) {
                LOG.info("The limit of {} for max-concurrent-requests of {} does not apply to a client of the service [{}]: the service sets max-concurrent-requests to 0, which disables the limit for all its clients.",
                    disabled.getMaxConcurrent(), configuration.getClass().getName(), service.getServiceId());
            }
        }
        return limiter;
    }

    /**
     * A selection that carries a permit to the end of an exchange the load balancer did not
     * select, e.g. to an absolute URI, without reporting to a balancer.
     *
     * @param serviceId The service id of the instance
     * @param uri       The URI of the exchange
     * @param end       Gives the permit back
     * @return The selection
     */
    public static LoadBalancerSelection carrier(String serviceId, URI uri, Runnable end) {
        return LoadBalancerSelection.carrier(ServiceInstance.of(serviceId, uri), end);
    }

    /**
     * Give back a permit, if any.
     *
     * @param permit The permit, or {@code null}
     */
    public static void giveBack(@Nullable Runnable permit) {
        if (permit != null) {
            permit.run();
        }
    }

    /**
     * The selection of an exchange that continues another one, e.g. after a redirect, and ends
     * the permit that one carries: the selection of the load balancer, or for an absolute URI it
     * did not select, a {@link #carrier}.
     *
     * @param selection The selection of the load balancer, or {@code null}
     * @param uri       The URI of the exchange
     * @param carried   The carried permit, or {@code null} for none
     * @return The selection of the exchange
     */
    public static @Nullable LoadBalancerSelection carry(@Nullable LoadBalancerSelection selection, URI uri, @Nullable Runnable carried) {
        if (carried == null) {
            return selection;
        }
        return selection == null ? carrier(REDIRECT_TARGET, uri, carried) : selection.withEnd(carried);
    }

    /**
     * @param limiter The limiter whose cap is reached
     * @return The failure of an exchange over the cap
     */
    public static ConcurrencyLimitExceededException overCap(ClientConcurrencyLimiter limiter) {
        return new ConcurrencyLimitExceededException(limiter.getName(),
            "The limit of " + limiter.getMaxConcurrent() + " concurrent requests of [" + limiter.getName() + "] was reached");
    }

    /**
     * Take a permit of a limiter and select a target with it, see {@link #select}, or fail at
     * once when the cap is reached.
     *
     * @param limiter  The limiter
     * @param decorate Decorates the failure with the details of the client
     * @param select   Selects the target, given the permit its selection ends
     * @param release  Releases a selection that arrived after a cancellation
     * @param <T>      The type of the selection
     * @return The flow of the selection
     */
    public static <T> ExecutionFlow<T> acquire(ClientConcurrencyLimiter limiter,
                                               UnaryOperator<ConcurrencyLimitExceededException> decorate,
                                               Function<Runnable, ExecutionFlow<T>> select, Consumer<T> release) {
        Runnable permit = limiter.tryAcquire();
        if (permit == null) {
            return ExecutionFlow.error(decorate.apply(overCap(limiter)));
        }
        return select(permit, select, release);
    }

    /**
     * Select a target with a permit: the permit is given back if the selection throws, and is
     * then handed off to it, see {@link #handOff}.
     *
     * @param permit  The permit
     * @param select  Selects the target, given the permit its selection ends
     * @param release Releases a selection that arrived after a cancellation
     * @param <T>     The type of the selection
     * @return The flow of the selection
     */
    public static <T> ExecutionFlow<T> select(Runnable permit, Function<Runnable, ExecutionFlow<T>> select, Consumer<T> release) {
        ExecutionFlow<T> selected;
        try {
            selected = select.apply(permit);
        } catch (RuntimeException e) {
            permit.run();
            return ExecutionFlow.error(e);
        }
        return handOff(selected, permit, release);
    }

    /**
     * Whichever comes first wins: the selection, which then ends the permit with the exchange,
     * or the cancellation, which gives the permit back. A selection that arrives later, from a
     * future the cancellation could not stop, is released, not forwarded. A cancellation once the
     * instance was selected, e.g. of a {@code Mono} that cancels its source once it emitted, is
     * for the exchange to handle.
     *
     * @param selected The flow of the selection, which owns the permit once it completes
     * @param permit   The permit
     * @param release  Releases a selection that arrived after the cancellation
     * @param <T>      The type of the selection
     * @return The flow of the selection
     */
    public static <T> ExecutionFlow<T> handOff(ExecutionFlow<T> selected, Runnable permit, Consumer<T> release) {
        if (selected.tryComplete() != null) {
            // a synchronous balancer: no cancellation can come in between
            return selected.onErrorResume(e -> {
                permit.run();
                return ExecutionFlow.error(e);
            });
        }
        DelayedExecutionFlow<T> target = DelayedExecutionFlow.create();
        AtomicBoolean decided = new AtomicBoolean();
        selected.onComplete((@Nullable T resolved, @Nullable Throwable failure) -> {
            if (!decided.compareAndSet(false, true)) {
                if (resolved != null) {
                    release.accept(resolved);
                }
                permit.run();
            } else if (failure != null) {
                permit.run();
                target.completeExceptionally(failure);
            } else {
                target.complete(resolved);
            }
        });
        target.onCancel(() -> {
            if (decided.compareAndSet(false, true)) {
                selected.cancel();
                permit.run();
            }
        });
        return target;
    }

    /**
     * Like {@link #handOff(ExecutionFlow, Runnable, Consumer)}, and gives the permit back if the
     * flow cannot even be started, e.g. a transport that rejects the caller synchronously.
     *
     * @param start   Starts the flow, which owns the permit once it completes
     * @param permit  The permit
     * @param release Releases a result that arrived after the cancellation
     * @param <T>     The type of the result
     * @return The flow
     */
    public static <T> ExecutionFlow<T> handOff(Supplier<ExecutionFlow<T>> start, Runnable permit, Consumer<T> release) {
        ExecutionFlow<T> started;
        try {
            started = start.get();
        } catch (RuntimeException e) {
            permit.run();
            throw e;
        }
        return handOff(started, permit, release);
    }

    /**
     * Resolve the target of a request that keeps the permit it carries: the resolution takes no
     * permit of its own, and the request is not marked for later exchanges, e.g. a retry.
     *
     * @param request The request, resolved without admission
     * @param carried The permit carried over
     * @param resolve Resolves the target, synchronously deciding about admission
     * @param release Releases a target that arrived after the cancellation
     * @param <T>     The type of the target
     * @return The flow of the target
     */
    public static <T> ExecutionFlow<T> resolveCarrying(HttpRequest<?> request, Runnable carried,
                                                       Function<HttpRequest<?>, ExecutionFlow<T>> resolve, Consumer<T> release) {
        return handOff(() -> {
            request.setAttribute(NO_CONCURRENCY_LIMIT, true);
            try {
                return resolve.apply(request);
            } finally {
                request.removeAttribute(NO_CONCURRENCY_LIMIT, Object.class);
            }
        }, carried, release);
    }

    /**
     * @param start Starts the flow
     * @param <T>   The type of the result
     * @return The flow, or a failed flow if starting it threw
     */
    public static <T> ExecutionFlow<T> started(Supplier<ExecutionFlow<T>> start) {
        try {
            return start.get();
        } catch (RuntimeException e) {
            return ExecutionFlow.error(e);
        }
    }
}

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

import io.micronaut.context.BeanContext;
import io.micronaut.context.exceptions.ConfigurationException;
import io.micronaut.core.annotation.Experimental;
import io.micronaut.core.annotation.Internal;
import io.micronaut.inject.qualifiers.Qualifiers;
import jakarta.annotation.PreDestroy;
import jakarta.inject.Singleton;
import org.jspecify.annotations.Nullable;

import java.time.Duration;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.function.Supplier;

/**
 * The limiters of the limits of {@link ConcurrencyLimit} configured under
 * {@code micronaut.server.concurrency-limits}, including the global one.
 *
 * @since 5.4.0
 */
@Singleton
@Experimental
public final class ConcurrencyLimiterRegistry {

    private final Map<String, Limit> limits;
    /**
     * The timer of the wait timeouts, started on first use, see {@link #timer()}. Guarded by
     * {@link #timerLock}. It is the limiters' own, so that the shared scheduler of the
     * application, when busy, cannot keep a waiting request from being rejected at its deadline.
     */
    private @Nullable ScheduledExecutorService timer;
    /**
     * Whether the registry is closed: no timer is started anymore. Guarded by {@link #timerLock}.
     */
    private boolean closed;
    private final Object timerLock = new Object();
    private final Map<String, ConcurrencyLimiter> limiters;

    /**
     * @param configurations The configured limits
     * @param beanContext The bean context, to find the key resolvers
     */
    @Internal
    ConcurrencyLimiterRegistry(List<ConcurrencyLimitConfiguration> configurations,
                               BeanContext beanContext) {
        // each completion on a virtual thread of its own: a rejection at a deadline never queues
        // behind the work the limit protects, e.g. on a saturated executor of the application,
        // and a blocking callback of one future cannot delay the completion of another
        Executor completions = command -> Thread.ofVirtual().name("concurrency-limit-completion").start(command);
        Supplier<ScheduledExecutorService> schedulerSupplier = this::timer;
        Map<String, Limit> limits = new LinkedHashMap<>();
        Map<String, ConcurrencyLimiter> limiters = new LinkedHashMap<>();
        for (ConcurrencyLimitConfiguration configuration : configurations) {
            String name = configuration.getName();
            ConcurrencyLimiter limiter;
            try {
                limiter = new ConcurrencyLimiter(name, configuration.getMaxConcurrent(), configuration.getMaxWaitTime(), schedulerSupplier, completions);
            } catch (IllegalArgumentException e) {
                throw new ConfigurationException(Objects.requireNonNullElse(e.getMessage(), "Invalid concurrency limit " + name), e);
            }
            Duration retryAfter = configuration.getRetryAfter();
            if (retryAfter != null && retryAfter.isNegative()) {
                throw new ConfigurationException("retry-after of concurrency limit " + name + " must not be negative, but was " + retryAfter);
            }
            ConcurrencyLimitConfiguration.Position position = configuration.getPosition();
            if (ConcurrencyLimit.GLOBAL.equals(name) && position != ConcurrencyLimitConfiguration.Position.BEFORE_SECURITY) {
                throw new ConfigurationException("The global concurrency limit runs before the route is matched, so before security: its position cannot be " + position);
            }
            ConcurrencyLimitKeyResolver keyResolver = beanContext.findBean(ConcurrencyLimitKeyResolver.class, Qualifiers.byName(name)).orElse(null);
            limits.put(name, new Limit(limiter, keyResolver, retryAfter, position));
            limiters.put(name, limiter);
        }
        this.limits = limits;
        this.limiters = Collections.unmodifiableMap(limiters);
    }

    /**
     * Settle the waits of the limiters, and stop their timer.
     */
    @PreDestroy
    @Internal
    void close() {
        // settle the waits before their timer stops, so that none is left unresolved
        for (ConcurrencyLimiter limiter : limiters.values()) {
            limiter.close();
        }
        ScheduledExecutorService current;
        synchronized (timerLock) {
            closed = true;
            current = timer;
        }
        if (current != null) {
            current.shutdownNow();
        }
    }

    /**
     * The timer of the limiters, started on first use. A limiter that asks for it after the
     * registry closed, e.g. since it paused between queueing a wait and scheduling its timeout,
     * is refused rather than given a timer that nothing would stop: its wait was settled when
     * the registry closed its limiters.
     *
     * @return The timer
     * @throws RejectedExecutionException if the registry is closed
     */
    ScheduledExecutorService timer() {
        synchronized (timerLock) {
            if (closed) {
                throw new RejectedExecutionException("The concurrency limiters are closed");
            }
            ScheduledExecutorService current = timer;
            if (current == null) {
                current = newTimer();
                timer = current;
            }
            return current;
        }
    }

    private static ScheduledExecutorService newTimer() {
        ScheduledThreadPoolExecutor executor = new ScheduledThreadPoolExecutor(1, runnable -> {
            Thread thread = new Thread(runnable, "concurrency-limit-timer");
            thread.setDaemon(true);
            return thread;
        });
        // a waiter handed a permit cancels its timeout: drop it rather than keep it until its deadline
        executor.setRemoveOnCancelPolicy(true);
        return executor;
    }

    /**
     * @return The limiters by name, including the global one, if configured
     */
    public Map<String, ConcurrencyLimiter> getLimiters() {
        return limiters;
    }

    /**
     * @param name The name of the limit, {@value ConcurrencyLimit#GLOBAL} for the global one
     * @return The limiter, if the limit is configured
     */
    public Optional<ConcurrencyLimiter> findLimiter(String name) {
        return Optional.ofNullable(limiters.get(name));
    }

    /**
     * @param name The name of the limit, {@value ConcurrencyLimit#GLOBAL} for the global one
     * @return The limiter
     * @throws ConfigurationException if no limit with the name is configured
     */
    public ConcurrencyLimiter getLimiter(String name) {
        return findLimiter(name).orElseThrow(() -> notConfigured(name));
    }

    /**
     * @param name The name of the limit
     * @return The limit, with its key resolver
     * @throws ConfigurationException if no limit with the name is configured
     */
    @Internal
    Limit getLimit(String name) {
        Limit limit = limits.get(name);
        if (limit == null) {
            throw notConfigured(name);
        }
        return limit;
    }

    private static ConfigurationException notConfigured(String name) {
        return new ConfigurationException("Concurrency limit " + name + " is not configured. Set "
            + ConcurrencyLimitConfiguration.PREFIX + "." + name + ".max-concurrent");
    }

    /**
     * A configured limit.
     *
     * @param limiter The limiter
     * @param keyResolver The key resolver, or {@code null} for one key for all requests
     * @param retryAfter The value of the {@code Retry-After} header of a rejected request
     * @param position Where the limit runs among the filters
     */
    @Internal
    record Limit(ConcurrencyLimiter limiter, @Nullable ConcurrencyLimitKeyResolver keyResolver, @Nullable Duration retryAfter,
                 ConcurrencyLimitConfiguration.Position position) {
    }
}

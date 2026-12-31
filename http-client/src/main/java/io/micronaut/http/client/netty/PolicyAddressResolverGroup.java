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
package io.micronaut.http.client.netty;

import io.micronaut.http.client.HttpClientAddressPolicy;
import io.micronaut.http.client.exceptions.HttpClientException;
import io.netty.resolver.AbstractAddressResolver;
import io.netty.resolver.AddressResolver;
import io.netty.resolver.AddressResolverGroup;
import io.netty.util.concurrent.EventExecutor;
import io.netty.util.concurrent.Promise;
import io.netty.util.concurrent.ScheduledFuture;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * Resolve all candidates once, then give Netty only the validated socket addresses.
 * The delegate and its resolvers remain owned by the connection manager or the application.
 */
final class PolicyAddressResolverGroup extends AddressResolverGroup<InetSocketAddress> {
    /**
     * How often a client that keeps refusing lookups because its queue is full logs a warning.
     */
    static final long FULL_QUEUE_WARNING_INTERVAL_NANOS = TimeUnit.MINUTES.toNanos(1);
    private static final Logger LOG = LoggerFactory.getLogger(PolicyAddressResolverGroup.class);

    private final AddressResolverGroup<?> delegate;
    private final HttpClientAddressPolicy policy;
    private final Supplier<ConnectionManager.ResolutionExecutor> lookupExecutor;
    private final @Nullable Duration maxQueueWait;
    private final LongSupplier nanoClock;
    private final AtomicLong nextFullQueueWarning;
    private final LongAdder refusedSinceWarning = new LongAdder();

    /**
     * @param delegate The resolver group that looks the addresses up
     * @param policy The policy that checks the addresses
     * @param lookupExecutor The workers that run the lookups
     * @param maxQueueWait How long a lookup may wait for a worker before it fails without running,
     * or {@code null} to wait without limit
     */
    PolicyAddressResolverGroup(AddressResolverGroup<?> delegate, HttpClientAddressPolicy policy,
                               Supplier<ConnectionManager.ResolutionExecutor> lookupExecutor, @Nullable Duration maxQueueWait) {
        this(delegate, policy, lookupExecutor, maxQueueWait, System::nanoTime);
    }

    PolicyAddressResolverGroup(AddressResolverGroup<?> delegate, HttpClientAddressPolicy policy,
                               Supplier<ConnectionManager.ResolutionExecutor> lookupExecutor, @Nullable Duration maxQueueWait,
                               LongSupplier nanoClock) {
        this.delegate = delegate;
        this.policy = policy;
        this.lookupExecutor = lookupExecutor;
        this.maxQueueWait = maxQueueWait;
        this.nanoClock = nanoClock;
        this.nextFullQueueWarning = new AtomicLong(nanoClock.getAsLong());
    }

    AddressResolverGroup<?> delegate() {
        return delegate;
    }

    HttpClientAddressPolicy policy() {
        return policy;
    }

    @Nullable Duration maxQueueWait() {
        return maxQueueWait;
    }

    @Override
    protected AddressResolver<InetSocketAddress> newResolver(EventExecutor executor) {
        // the delegate closes its resolvers
        //noinspection AutoCloseableResource
        AddressResolver<?> resolver = delegate.getResolver(executor);
        return new AbstractAddressResolver<>(executor, InetSocketAddress.class) {
            @Override
            protected boolean doIsResolved(InetSocketAddress address) {
                // Even an address resolved by the caller must pass the policy.
                return false;
            }

            @Override
            protected void doResolve(InetSocketAddress address, Promise<InetSocketAddress> promise) {
                Promise<List<InetSocketAddress>> all = executor.newPromise();
                all.addListener(future -> {
                    if (future.isSuccess()) {
                        promise.trySuccess(all.getNow().getFirst());
                    } else {
                        promise.tryFailure(future.cause());
                    }
                });
                promise.addListener(future -> {
                    if (future.isCancelled()) {
                        // the lookup only observes its own promise: a cancelled caller must free its place in the queue
                        all.cancel(false);
                    }
                });
                doResolveAll(address, all);
            }

            @Override
            protected void doResolveAll(InetSocketAddress address, Promise<List<InetSocketAddress>> promise) {
                // The default JDK lookup blocks. Use the same bounded workers as Alt-Svc resolution.
                // Any throwable must fail the promise: nothing else bounds the wait for a connection
                // that has not started to connect, and a policy written in Groovy or Kotlin can
                // throw a checked exception.
                var pending = new PendingLookup(promise, address.getHostString(), maxQueueWait, System.nanoTime(), () -> {
                    try {
                        var lookup = resolver.resolveAll(address);
                        lookup.addListener(future -> {
                            if (!future.isSuccess()) {
                                promise.tryFailure(future.cause());
                                return;
                            }
                            try {
                                promise.trySuccess(validate(address, lookup.getNow()));
                            } catch (Throwable e) {
                                promise.tryFailure(e);
                            }
                        });
                    } catch (Throwable e) {
                        promise.tryFailure(e);
                    }
                });
                ConnectionManager.ResolutionExecutor workers = lookupExecutor.get();
                try {
                    workers.execute(pending);
                    expireAtDeadline(executor, workers, pending);
                } catch (RejectedExecutionException e) {
                    if (workers.isShutdown()) {
                        promise.tryFailure(new HttpClientException("The HTTP client is closed", e));
                        return;
                    }
                    String message = "The address lookup for " + address.getHostString() + " was refused: all "
                        + ConnectionManager.MAX_RESOLUTION_THREADS + " lookup workers are busy and " + ConnectionManager.MAX_PENDING_RESOLUTIONS
                        + " lookups are waiting. A resolver that does not block, selected with address-resolver-group-name, avoids this limit";
                    warnFullQueue(message);
                    promise.tryFailure(new HttpClientException(message, e));
                }
            }
        };
    }

    /**
     * Fails a lookup that still waits for a worker when its wait limit passes, and frees its slot in
     * the queue, so that neither the connection nor the lookups queued behind it wait for a worker
     * to become free. A lookup whose connection completes in any other way, for example because it
     * was cancelled, also leaves the queue at once.
     */
    private void expireAtDeadline(EventExecutor eventExecutor, ConnectionManager.ResolutionExecutor workers, PendingLookup pending) {
        Duration maxWait = pending.maxWait();
        ScheduledFuture<?> deadline = maxWait == null ? null : eventExecutor.schedule(() -> {
            if (workers.remove(pending)) {
                pending.expire();
            }
        }, maxWait.toNanos(), TimeUnit.NANOSECONDS);
        pending.promise().addListener(future -> {
            if (deadline != null) {
                deadline.cancel(false);
            }
            workers.remove(pending);
        });
    }

    /**
     * Logs a refusal because the queue is full at most once per {@link #FULL_QUEUE_WARNING_INTERVAL_NANOS}, with the
     * number of lookups refused since the previous warning, so that a saturated client stays visible without flooding the log.
     */
    private void warnFullQueue(String message) {
        refusedSinceWarning.increment();
        long now = nanoClock.getAsLong();
        long next = nextFullQueueWarning.get();
        if (now - next >= 0 && nextFullQueueWarning.compareAndSet(next, now + FULL_QUEUE_WARNING_INTERVAL_NANOS)) {
            LOG.warn("{} ({} lookups refused since the last warning)", message, refusedSinceWarning.sumThenReset());
        }
    }

    private List<InetSocketAddress> validate(InetSocketAddress target, List<? extends SocketAddress> candidates) {
        if (candidates.isEmpty()) {
            throw new HttpClientException("The resolver returned no addresses");
        }
        List<InetAddress> addresses = new ArrayList<>(candidates.size());
        for (SocketAddress candidate : candidates) {
            if (!(candidate instanceof InetSocketAddress socket) || socket.isUnresolved() || socket.getPort() != target.getPort()) {
                throw new HttpClientException("The resolver returned an invalid destination");
            }
            addresses.add(socket.getAddress());
        }
        List<InetAddress> checked = List.copyOf(addresses);
        try {
            policy.validate(target.getHostString(), target.getPort(), checked);
        } catch (Throwable e) {
            // the refusal often reaches end users, so the candidates are only logged
            LOG.debug("The HTTP client address policy refused {}:{} with the addresses {}: {}",
                target.getHostString(), target.getPort(), checked, e.toString());
            throw e;
        }
        return addresses.stream().map(address -> new InetSocketAddress(address, target.getPort())).toList();
    }

    /**
     * A lookup that fails its promise if the client closes before a worker runs it, so that
     * the connection does not wait forever. A lookup that waited longer than its limit for a
     * worker fails without running: the request that wanted the connection has likely given up,
     * and a blocking lookup for it would delay the lookups queued behind it. A timer on the event
     * loop fails it at the limit while it is queued; this check covers a lookup that a worker
     * took from the queue just before the timer ran.
     *
     * @param promise The promise of the connection that waits for the lookup
     * @param host The host to look up
     * @param maxWait How long the lookup may wait for a worker, or {@code null} for no limit
     * @param queuedAt When the lookup was queued, in {@link System#nanoTime()} units
     * @param task The lookup
     */
    record PendingLookup(Promise<?> promise, String host, @Nullable Duration maxWait, long queuedAt, Runnable task) implements Runnable {
        @Override
        public void run() {
            if (promise.isDone()) {
                return;
            }
            if (maxWait != null && System.nanoTime() - queuedAt > maxWait.toNanos()) {
                expire();
                return;
            }
            task.run();
        }

        void expire() {
            promise.tryFailure(new HttpClientException("The address lookup for " + host + " waited more than " + maxWait
                + " for a lookup worker and was dropped"));
        }

        void abandon() {
            promise.tryFailure(new HttpClientException("The HTTP client was closed before the address lookup started"));
        }
    }
}

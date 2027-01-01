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

import io.micronaut.core.annotation.Internal;
import io.netty.resolver.AddressResolver;
import io.netty.resolver.AddressResolverGroup;
import io.netty.resolver.InetNameResolver;
import io.netty.resolver.RoundRobinInetAddressResolver;
import io.netty.util.concurrent.EventExecutor;
import io.netty.util.concurrent.Promise;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.UnknownHostException;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Resolves host names with the JDK resolver on a few threads of its own instead of on the event
 * loop, which the JDK resolver would block for as long as a name server takes to answer. The
 * isolated clients of a registry share it, so that a slow name server, which the host of an
 * untrusted URL can choose, stalls neither the event loops nor more than these threads: a lookup
 * that finds no thread free fails at once.
 *
 * @since 5.3.4
 */
@Internal
final class OffloadedAddressResolverGroup extends AddressResolverGroup<InetSocketAddress> {
    /**
     * The maximum number of lookups that run at once.
     */
    static final int MAX_LOOKUPS = 8;
    /**
     * The least time between two warnings about rejected lookups.
     */
    private static final long WARNING_INTERVAL_NANOS = TimeUnit.MINUTES.toNanos(1);
    private static final Logger LOG = LoggerFactory.getLogger(OffloadedAddressResolverGroup.class);

    private final ThreadPoolExecutor executor;
    private final boolean roundRobin;
    private final Lookup lookup;
    private final AtomicLong rejected = new AtomicLong();
    private final AtomicLong nextWarning = new AtomicLong(System.nanoTime());

    /**
     * @param roundRobin Whether a connection uses a random address of a host rather than the first
     */
    OffloadedAddressResolverGroup(boolean roundRobin) {
        this(roundRobin, MAX_LOOKUPS, InetAddress::getAllByName);
    }

    /**
     * @param roundRobin Whether a connection uses a random address of a host rather than the first
     * @param maxLookups The maximum number of lookups that run at once
     * @param lookup     Looks the addresses of a host up, blocking
     */
    OffloadedAddressResolverGroup(boolean roundRobin, int maxLookups, Lookup lookup) {
        this.roundRobin = roundRobin;
        this.lookup = lookup;
        this.executor = new ThreadPoolExecutor(0, maxLookups, 60, TimeUnit.SECONDS, new SynchronousQueue<>(), runnable -> {
            Thread thread = new Thread(runnable, "micronaut-isolated-http-resolver");
            thread.setDaemon(true);
            return thread;
        });
    }

    @Override
    @SuppressWarnings("resource") // the address resolver that is returned closes the name resolvers it wraps
    protected AddressResolver<InetSocketAddress> newResolver(EventExecutor eventLoop) {
        var names = new OffloadedNameResolver(eventLoop);
        return roundRobin ? new RoundRobinInetAddressResolver(eventLoop, names).asAddressResolver() : names.asAddressResolver();
    }

    @Override
    public void close() {
        super.close();
        executor.shutdownNow();
    }

    /**
     * Warns, at most once a minute, that lookups were rejected: the isolated clients of the
     * registry share the lookup threads, so slow name servers chosen for one feature make the
     * fetches of another fail.
     */
    private void warnRejected() {
        long count = rejected.incrementAndGet();
        long now = System.nanoTime();
        long next = nextWarning.get();
        if (now - next >= 0 && nextWarning.compareAndSet(next, now + WARNING_INTERVAL_NANOS) && LOG.isWarnEnabled()) {
            LOG.warn("{} host name lookups of isolated HTTP clients have failed so far because all {} lookup threads were busy, "
                + "for instance with name servers that do not answer. Set address-resolver-group-name to a resolver "
                + "with a query timeout for hosts that untrusted input chooses", count, executor.getMaximumPoolSize());
        }
    }

    /**
     * Completes the lookups of an event loop from the threads of the group.
     */
    private final class OffloadedNameResolver extends InetNameResolver {
        OffloadedNameResolver(EventExecutor eventLoop) {
            super(eventLoop);
        }

        @Override
        protected void doResolve(String inetHost, Promise<InetAddress> promise) {
            lookUp(inetHost, promise, () -> lookup.lookUp(inetHost)[0]);
        }

        @Override
        protected void doResolveAll(String inetHost, Promise<List<InetAddress>> promise) {
            lookUp(inetHost, promise, () -> Arrays.asList(lookup.lookUp(inetHost)));
        }

        private <T> void lookUp(String inetHost, Promise<T> promise, Callable<T> task) {
            try {
                executor.execute(() -> {
                    try {
                        promise.trySuccess(task.call());
                    } catch (Exception e) {
                        promise.tryFailure(e);
                    }
                });
            } catch (RejectedExecutionException e) {
                var failure = new UnknownHostException("Not resolving " + inetHost + ": the " + executor.getMaximumPoolSize()
                    + " lookups of isolated HTTP clients that may run at once are all running");
                failure.initCause(e);
                promise.tryFailure(failure);
                warnRejected();
            }
        }
    }

    /**
     * Looks the addresses of a host up.
     */
    @FunctionalInterface
    interface Lookup {
        /**
         * Looks the addresses of a host up, blocking.
         *
         * @param host The host name
         * @return The addresses of the host, at least one
         * @throws UnknownHostException If the host has no address
         */
        InetAddress[] lookUp(String host) throws UnknownHostException;
    }
}

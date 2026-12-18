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
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Supplier;

/**
 * Resolve all candidates once, then give Netty only the validated socket addresses.
 * The delegate and its resolvers remain owned by the connection manager or the application.
 */
final class PolicyAddressResolverGroup extends AddressResolverGroup<InetSocketAddress> {
    private static final Logger LOG = LoggerFactory.getLogger(PolicyAddressResolverGroup.class);

    private final AddressResolverGroup<?> delegate;
    private final HttpClientAddressPolicy policy;
    private final Supplier<ConnectionManager.ResolutionExecutor> lookupExecutor;

    PolicyAddressResolverGroup(AddressResolverGroup<?> delegate, HttpClientAddressPolicy policy, Supplier<ConnectionManager.ResolutionExecutor> lookupExecutor) {
        this.delegate = delegate;
        this.policy = policy;
        this.lookupExecutor = lookupExecutor;
    }

    AddressResolverGroup<?> delegate() {
        return delegate;
    }

    HttpClientAddressPolicy policy() {
        return policy;
    }

    @Override
    protected AddressResolver<InetSocketAddress> newResolver(EventExecutor executor) {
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
                doResolveAll(address, all);
            }

            @Override
            protected void doResolveAll(InetSocketAddress address, Promise<List<InetSocketAddress>> promise) {
                // The default JDK lookup blocks. Use the same bounded workers as Alt-Svc resolution.
                // Any throwable must fail the promise: nothing else bounds the wait for a connection
                // that has not started to connect, and a policy written in Groovy or Kotlin can
                // throw a checked exception.
                var pending = new PendingLookup(promise, () -> {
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
                } catch (RejectedExecutionException e) {
                    promise.tryFailure(workers.isShutdown()
                        ? new HttpClientException("The HTTP client is closed", e)
                        : new HttpClientException("The address lookup for " + address.getHostString() + " was refused: all "
                            + ConnectionManager.MAX_RESOLUTION_THREADS + " lookup workers are busy and " + ConnectionManager.MAX_PENDING_RESOLUTIONS
                            + " lookups are waiting. A resolver that does not block, selected with address-resolver-group-name, avoids this limit", e));
                }
            }
        };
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
     * the connection does not wait forever.
     *
     * @param promise The promise of the connection that waits for the lookup
     * @param task The lookup
     */
    record PendingLookup(Promise<?> promise, Runnable task) implements Runnable {
        @Override
        public void run() {
            task.run();
        }

        void abandon() {
            promise.tryFailure(new HttpClientException("The HTTP client was closed before the address lookup started"));
        }
    }
}

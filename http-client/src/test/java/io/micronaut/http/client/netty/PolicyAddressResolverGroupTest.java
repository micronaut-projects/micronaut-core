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

import io.micronaut.http.client.exceptions.HttpClientException;
import io.netty.resolver.AbstractAddressResolver;
import io.netty.resolver.AddressResolver;
import io.netty.resolver.AddressResolverGroup;
import io.netty.util.concurrent.DefaultEventExecutor;
import io.netty.util.concurrent.EventExecutor;
import io.netty.util.concurrent.Future;
import io.netty.util.concurrent.Promise;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PolicyAddressResolverGroupTest {
    private static final int WORKERS = 8;

    private final ConnectionManager.ResolutionExecutor executor = new ConnectionManager.ResolutionExecutor(true);
    private final CountDownLatch release = new CountDownLatch(1);

    @AfterEach
    void tearDown() {
        release.countDown();
        executor.shutdown();
    }

    @Test
    void aPrimaryLookupWaitsForABusyWorker() throws InterruptedException {
        occupyAllWorkers();
        var ran = new CountDownLatch(1);

        executor.execute(ran::countDown);

        assertEquals(1, executor.queuedLookups());
        release.countDown();
        assertTrue(ran.await(10, TimeUnit.SECONDS));
    }

    @Test
    void closingTheClientFailsAQueuedLookup() throws InterruptedException {
        occupyAllWorkers();
        EventExecutor eventExecutor = new DefaultEventExecutor();
        var group = new PolicyAddressResolverGroup(new LoopbackResolverGroup(), (host, port, addresses) -> { }, executor::execute);
        try {
            Future<List<InetSocketAddress>> lookup = group.getResolver(eventExecutor)
                .resolveAll(InetSocketAddress.createUnresolved("example.com", 80));
            assertEquals(1, executor.queuedLookups());

            executor.shutdown();

            assertTrue(lookup.await(10, TimeUnit.SECONDS));
            assertInstanceOf(HttpClientException.class, lookup.cause());
        } finally {
            group.close();
            eventExecutor.shutdownGracefully(0, 0, TimeUnit.SECONDS);
        }
    }

    private void occupyAllWorkers() throws InterruptedException {
        var started = new CountDownLatch(WORKERS);
        for (int i = 0; i < WORKERS; i++) {
            executor.execute(() -> {
                started.countDown();
                try {
                    release.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });
        }
        assertTrue(started.await(10, TimeUnit.SECONDS));
    }

    private static final class LoopbackResolverGroup extends AddressResolverGroup<InetSocketAddress> {
        @Override
        protected AddressResolver<InetSocketAddress> newResolver(EventExecutor executor) {
            return new AbstractAddressResolver<>(executor) {
                @Override
                protected boolean doIsResolved(InetSocketAddress address) {
                    return !address.isUnresolved();
                }

                @Override
                protected void doResolve(InetSocketAddress address, Promise<InetSocketAddress> promise) {
                    promise.setSuccess(new InetSocketAddress(InetAddress.getLoopbackAddress(), address.getPort()));
                }

                @Override
                protected void doResolveAll(InetSocketAddress address, Promise<List<InetSocketAddress>> promise) {
                    promise.setSuccess(List.of(new InetSocketAddress(InetAddress.getLoopbackAddress(), address.getPort())));
                }
            };
        }
    }
}

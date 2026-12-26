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

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.netty.channel.DefaultEventLoop;
import io.netty.channel.EventLoop;
import io.netty.util.concurrent.Future;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.UnknownHostException;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OffloadedAddressResolverGroupTest {
    private static final InetAddress FIRST = address(10, 0, 0, 1);
    private static final InetAddress SECOND = address(10, 0, 0, 2);

    private final EventLoop eventLoop = new DefaultEventLoop();
    private final CountDownLatch release = new CountDownLatch(1);

    @AfterEach
    void stopEventLoop() {
        release.countDown();
        eventLoop.shutdownGracefully(0, 0, TimeUnit.SECONDS).awaitUninterruptibly();
    }

    @Test
    void looksUpOffTheEventLoopWhichStaysFree() throws Exception {
        var lookupThread = new AtomicReference<String>();
        var started = new CountDownLatch(1);
        try (var group = new OffloadedAddressResolverGroup(false, 1, host -> {
            lookupThread.set(Thread.currentThread().getName());
            started.countDown();
            await(release);
            return new InetAddress[] {FIRST, SECOND};
        })) {
            Future<InetSocketAddress> resolution = resolve(group, "slow.example");
            assertTrue(started.await(5, TimeUnit.SECONDS), "lookup started");
            assertTrue(eventLoop.submit(() -> { }).await(5, TimeUnit.SECONDS), "the event loop runs other tasks during the lookup");
            assertFalse(resolution.isDone(), "the lookup still runs");

            release.countDown();
            assertTrue(resolution.await(5, TimeUnit.SECONDS), "resolved");
            assertEquals(new InetSocketAddress(FIRST, 80), resolution.getNow(), "the first address");
            assertEquals("micronaut-isolated-http-resolver", lookupThread.get(), "lookup thread");
        }
    }

    @Test
    void failsAtOnceWhenEveryLookupThreadIsBusy() throws Exception {
        var started = new CountDownLatch(1);
        try (var group = new OffloadedAddressResolverGroup(false, 1, host -> {
            started.countDown();
            await(release);
            return new InetAddress[] {FIRST};
        })) {
            Future<InetSocketAddress> first = resolve(group, "slow.example");
            assertTrue(started.await(5, TimeUnit.SECONDS), "first lookup started");

            Future<InetSocketAddress> second = resolve(group, "other.example");
            assertTrue(second.await(5, TimeUnit.SECONDS), "second lookup completed");
            var failure = assertInstanceOf(UnknownHostException.class, second.cause());
            assertTrue(failure.getMessage().contains("other.example"), failure.getMessage());
            assertTrue(failure.getMessage().contains("the 1 lookups"), failure.getMessage());
            assertFalse(first.isDone(), "the first lookup still runs");
        }
    }

    @Test
    void warnsOnceAMinuteAboutRejectedLookups() throws Exception {
        var warnings = new ListAppender<ILoggingEvent>();
        warnings.start();
        var logger = (Logger) LoggerFactory.getLogger(OffloadedAddressResolverGroup.class);
        logger.addAppender(warnings);
        var started = new CountDownLatch(1);
        try (var group = new OffloadedAddressResolverGroup(false, 1, host -> {
            started.countDown();
            await(release);
            return new InetAddress[] {FIRST};
        })) {
            resolve(group, "slow.example");
            assertTrue(started.await(5, TimeUnit.SECONDS), "first lookup started");
            assertTrue(resolve(group, "second.example").await(5, TimeUnit.SECONDS), "second lookup rejected");
            assertTrue(resolve(group, "third.example").await(5, TimeUnit.SECONDS), "third lookup rejected");

            assertEquals(1, warnings.list.size(), "one warning for both rejections");
            ILoggingEvent warning = warnings.list.get(0);
            assertEquals(Level.WARN, warning.getLevel());
            assertTrue(warning.getFormattedMessage().startsWith("1 host name lookups of isolated HTTP clients have failed so far because all 1 lookup threads were busy"),
                warning.getFormattedMessage());
            assertFalse(warning.getFormattedMessage().contains("second.example"), "no host name from untrusted input in the log");
        } finally {
            logger.detachAppender(warnings);
        }
    }

    @Test
    void reportsALookupFailure() throws Exception {
        try (var group = new OffloadedAddressResolverGroup(false, 1, host -> {
            throw new UnknownHostException(host);
        })) {
            Future<InetSocketAddress> resolution = resolve(group, "missing.example");
            assertTrue(resolution.await(5, TimeUnit.SECONDS), "completed");
            assertEquals("missing.example", assertInstanceOf(UnknownHostException.class, resolution.cause()).getMessage());
        }
    }

    @Test
    void picksOneOfTheAddressesInRoundRobinMode() throws Exception {
        try (var group = new OffloadedAddressResolverGroup(true, 1, host -> new InetAddress[] {FIRST, SECOND})) {
            Future<InetSocketAddress> resolution = resolve(group, "many.example");
            assertTrue(resolution.await(5, TimeUnit.SECONDS), "resolved");
            assertTrue(resolution.isSuccess(), "resolved");
            assertTrue(Set.of(FIRST, SECOND).contains(resolution.getNow().getAddress()), resolution.getNow().toString());
        }
    }

    @Test
    void stopsLookingUpOnceClosed() throws Exception {
        var group = new OffloadedAddressResolverGroup(false, 1, host -> new InetAddress[] {FIRST});
        var resolver = group.getResolver(eventLoop);
        group.close();

        Future<InetSocketAddress> resolution = resolver.resolve(InetSocketAddress.createUnresolved("after.example", 80));
        assertTrue(resolution.await(5, TimeUnit.SECONDS), "completed");
        assertFalse(resolution.isSuccess(), "no lookup after close");
    }

    private Future<InetSocketAddress> resolve(OffloadedAddressResolverGroup group, String host) {
        return group.getResolver(eventLoop).resolve(InetSocketAddress.createUnresolved(host, 80));
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await(10, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static InetAddress address(int a, int b, int c, int d) {
        try {
            return InetAddress.getByAddress(new byte[] {(byte) a, (byte) b, (byte) c, (byte) d});
        } catch (UnknownHostException e) {
            throw new IllegalStateException(e);
        }
    }
}

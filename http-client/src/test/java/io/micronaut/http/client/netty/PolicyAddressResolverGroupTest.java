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
import io.micronaut.http.client.HttpClientAddressPolicy;
import io.micronaut.http.client.exceptions.HttpClientException;
import io.netty.resolver.AbstractAddressResolver;
import io.netty.resolver.AddressResolver;
import io.netty.resolver.AddressResolverGroup;
import io.netty.util.concurrent.DefaultEventExecutor;
import io.netty.util.concurrent.EventExecutor;
import io.netty.util.concurrent.Future;
import io.netty.util.concurrent.ImmediateEventExecutor;
import io.netty.util.concurrent.Promise;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PolicyAddressResolverGroupTest {
    private static final int WORKERS = 8;

    private final ConnectionManager.ResolutionExecutor executor = ConnectionManager.ResolutionExecutor.forConnections();
    private final CountDownLatch release = new CountDownLatch(1);

    @AfterEach
    void tearDown() {
        release.countDown();
        executor.shutdown();
    }

    @Test
    void closingTheClientFailsAQueuedLookup() throws InterruptedException {
        occupyAllWorkers();
        EventExecutor eventExecutor = new DefaultEventExecutor();
        var group = new PolicyAddressResolverGroup(new FixedAnswerResolverGroup(target -> List.of(loopback(target.getPort()))), (host, port, addresses) -> { }, () -> executor, null);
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

    @Test
    void theSingleResultIsTheFirstCheckedAddress() throws InterruptedException {
        InetSocketAddress first = new InetSocketAddress(InetAddress.ofLiteral("192.0.2.1"), 80);
        InetSocketAddress second = new InetSocketAddress(InetAddress.ofLiteral("192.0.2.2"), 80);
        List<List<InetAddress>> checked = new CopyOnWriteArrayList<>();

        Future<InetSocketAddress> lookup = withResolver(target -> List.of(first, second),
            (host, port, addresses) -> checked.add(addresses),
            resolver -> resolver.resolve(InetSocketAddress.createUnresolved("example.com", 80)));

        assertEquals(first, lookup.getNow());
        assertEquals(List.of(List.of(first.getAddress(), second.getAddress())), checked);
    }

    @Test
    void anAddressResolvedByTheCallerIsStillChecked() throws InterruptedException {
        InetSocketAddress literal = loopback(8080);
        List<String> checked = new CopyOnWriteArrayList<>();

        Future<List<InetSocketAddress>> lookup = withResolver(target -> List.of(target),
            (host, port, addresses) -> checked.add(host + ":" + port + "=" + addresses),
            resolver -> resolver.resolveAll(literal));

        assertEquals(List.of(literal), lookup.getNow());
        assertEquals(List.of(literal.getHostString() + ":8080=" + List.of(literal.getAddress())), checked);
    }

    @Test
    void theRefusalOfThePolicyFailsTheLookupAndLogsTheCandidates() throws InterruptedException {
        var refusal = new HttpClientException("refused");
        var logger = (Logger) LoggerFactory.getLogger(PolicyAddressResolverGroup.class);
        Level previous = logger.getLevel();
        var events = new ListAppender<ILoggingEvent>();
        events.start();
        logger.addAppender(events);
        logger.setLevel(Level.DEBUG);
        try {
            Future<List<InetSocketAddress>> lookup = withResolver(target -> List.of(loopback(target.getPort())),
                (host, port, addresses) -> {
                    throw refusal;
                },
                resolver -> resolver.resolveAll(InetSocketAddress.createUnresolved("example.com", 80)));

            assertSame(refusal, lookup.cause());
            // other tests running at the same time may log through the same logger: keep this lookup only
            String expected = "The HTTP client address policy refused example.com:80 with the addresses "
                + List.of(InetAddress.getLoopbackAddress()) + ": " + refusal;
            assertTrue(List.copyOf(events.list).stream().anyMatch(event -> event.getLevel() == Level.DEBUG
                && expected.equals(event.getFormattedMessage())), () -> "Expected the log line " + expected);
        } finally {
            logger.detachAppender(events);
            logger.setLevel(previous);
        }
    }

    @Test
    void aFailedLookupIsNotChecked() throws InterruptedException {
        var failure = new IllegalStateException("no such host");
        List<InetAddress> checked = new CopyOnWriteArrayList<>();

        Future<List<InetSocketAddress>> lookup = withResolver(target -> {
                throw failure;
            },
            (host, port, addresses) -> checked.addAll(addresses),
            resolver -> resolver.resolveAll(InetSocketAddress.createUnresolved("example.com", 80)));

        assertSame(failure, lookup.cause());
        assertTrue(checked.isEmpty());
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("invalidAnswers")
    void anInvalidAnswerFailsTheLookupWithoutAskingThePolicy(String scenario, List<? extends SocketAddress> answers) throws InterruptedException {
        List<InetAddress> checked = new CopyOnWriteArrayList<>();

        Future<List<InetSocketAddress>> lookup = withResolver(target -> answers,
            (host, port, addresses) -> checked.addAll(addresses),
            resolver -> resolver.resolveAll(InetSocketAddress.createUnresolved("example.com", 80)));

        assertInstanceOf(HttpClientException.class, lookup.cause(), scenario);
        assertTrue(checked.isEmpty(), scenario);
    }

    static Stream<Arguments> invalidAnswers() {
        return Stream.of(
            Arguments.of("no address", List.of()),
            Arguments.of("an unresolved address", List.of(InetSocketAddress.createUnresolved("example.com", 80))),
            Arguments.of("another port", List.of(loopback(80), loopback(81)))
        );
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("policyFailures")
    void anyThrowableOfThePolicyFailsTheLookup(Throwable failure) throws InterruptedException {
        Future<List<InetSocketAddress>> lookup = withResolver(target -> List.of(loopback(target.getPort())),
            (host, port, addresses) -> sneakyThrow(failure),
            resolver -> resolver.resolveAll(InetSocketAddress.createUnresolved("example.com", 80)));

        assertSame(failure, lookup.cause());
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("policyFailures")
    void anyThrowableOfTheResolverFailsTheLookup(Throwable failure) throws InterruptedException {
        Future<List<InetSocketAddress>> lookup = withResolver(target -> sneakyThrow(failure),
            (host, port, addresses) -> { },
            resolver -> resolver.resolveAll(InetSocketAddress.createUnresolved("example.com", 80)));

        assertSame(failure, lookup.cause());
    }

    static Stream<Throwable> policyFailures() {
        return Stream.of(new IOException("checked"), new AssertionError("error"));
    }

    @Test
    void aLookupBeyondTheQueueFailsAtOnce() throws InterruptedException {
        occupyAllWorkers();
        for (int i = 0; i < 64; i++) {
            executor.execute(() -> { });
        }

        Future<List<InetSocketAddress>> lookup = withResolver(target -> List.of(loopback(target.getPort())),
            (host, port, addresses) -> { },
            resolver -> resolver.resolveAll(InetSocketAddress.createUnresolved("example.com", 80)));

        var failure = assertInstanceOf(HttpClientException.class, lookup.cause());
        assertInstanceOf(RejectedExecutionException.class, failure.getCause());
        assertTrue(failure.getMessage().contains("example.com") && failure.getMessage().contains("address-resolver-group-name"), failure.getMessage());
    }

    @Test
    void aLookupAfterTheClientClosedSaysSo() throws InterruptedException {
        executor.shutdown();

        Future<List<InetSocketAddress>> lookup = withResolver(target -> List.of(loopback(target.getPort())),
            (host, port, addresses) -> { },
            resolver -> resolver.resolveAll(InetSocketAddress.createUnresolved("example.com", 80)));

        var failure = assertInstanceOf(HttpClientException.class, lookup.cause());
        assertEquals("The HTTP client is closed", failure.getMessage());
    }

    @SuppressWarnings("unchecked")
    private static <T, E extends Throwable> T sneakyThrow(Throwable failure) throws E {
        throw (E) failure;
    }

    @Test
    void aLookupThatWaitedTooLongForAWorkerFailsWithoutRunning() throws InterruptedException {
        occupyAllWorkers();
        var lookups = new AtomicInteger();
        EventExecutor eventExecutor = new DefaultEventExecutor();
        var group = new PolicyAddressResolverGroup(new FixedAnswerResolverGroup(target -> {
            lookups.incrementAndGet();
            return List.of(loopback(target.getPort()));
        }), (host, port, addresses) -> { }, () -> executor, Duration.ofMillis(1));
        try {
            Future<List<InetSocketAddress>> lookup = group.getResolver(eventExecutor)
                .resolveAll(InetSocketAddress.createUnresolved("example.com", 80));
            Thread.sleep(20);

            release.countDown();

            assertTrue(lookup.await(10, TimeUnit.SECONDS));
            var failure = assertInstanceOf(HttpClientException.class, lookup.cause());
            assertEquals("The address lookup for example.com waited more than PT0.001S for a lookup worker and was dropped", failure.getMessage());
            assertEquals(0, lookups.get());
        } finally {
            group.close();
            eventExecutor.shutdownGracefully(0, 0, TimeUnit.SECONDS);
        }
    }

    @Test
    void aQueuedLookupExpiresAtItsLimitWhileAllWorkersAreStillBusy() throws InterruptedException {
        occupyAllWorkers();
        var lookups = new AtomicInteger();
        EventExecutor eventExecutor = new DefaultEventExecutor();
        var group = new PolicyAddressResolverGroup(new FixedAnswerResolverGroup(target -> {
            lookups.incrementAndGet();
            return List.of(loopback(target.getPort()));
        }), (host, port, addresses) -> { }, () -> executor, Duration.ofMillis(50));
        try {
            Future<List<InetSocketAddress>> lookup = group.getResolver(eventExecutor)
                .resolveAll(InetSocketAddress.createUnresolved("example.com", 80));

            // the workers stay busy: only the limit can end the wait
            assertTrue(lookup.await(5, TimeUnit.SECONDS));
            var failure = assertInstanceOf(HttpClientException.class, lookup.cause());
            assertEquals("The address lookup for example.com waited more than PT0.05S for a lookup worker and was dropped", failure.getMessage());
            assertEquals(0, executor.queuedLookups());

            release.countDown();
            assertEquals(0, lookups.get());
        } finally {
            group.close();
            eventExecutor.shutdownGracefully(0, 0, TimeUnit.SECONDS);
        }
    }

    @ParameterizedTest(name = "all addresses: {0}")
    @ValueSource(booleans = {true, false})
    void aCancelledLookupLeavesTheQueueAtOnce(boolean all) throws InterruptedException {
        occupyAllWorkers();
        EventExecutor eventExecutor = new DefaultEventExecutor();
        var group = new PolicyAddressResolverGroup(new FixedAnswerResolverGroup(target -> List.of(loopback(target.getPort()))),
            (host, port, addresses) -> { }, () -> executor, Duration.ofHours(1));
        try {
            var resolver = group.getResolver(eventExecutor);
            var target = InetSocketAddress.createUnresolved("example.com", 80);
            Future<?> lookup = all ? resolver.resolveAll(target) : resolver.resolve(target);
            assertEquals(1, executor.queuedLookups());

            assertTrue(lookup.cancel(false));

            // the listeners of the lookup, and of the lookup of all addresses behind it, run on its event executor
            for (int i = 0; i < 2; i++) {
                assertTrue(eventExecutor.submit(() -> { }).await(5, TimeUnit.SECONDS));
            }
            assertEquals(0, executor.queuedLookups());
        } finally {
            group.close();
            eventExecutor.shutdownGracefully(0, 0, TimeUnit.SECONDS);
        }
    }

    @Test
    void aLookupThatRunsInTimeIsNotExpired() throws InterruptedException {
        EventExecutor eventExecutor = new DefaultEventExecutor();
        var group = new PolicyAddressResolverGroup(new FixedAnswerResolverGroup(target -> List.of(loopback(target.getPort()))),
            (host, port, addresses) -> { }, () -> executor, Duration.ofSeconds(30));
        try {
            Future<List<InetSocketAddress>> lookup = group.getResolver(eventExecutor)
                .resolveAll(InetSocketAddress.createUnresolved("example.com", 80));

            assertTrue(lookup.await(10, TimeUnit.SECONDS));
            assertEquals(List.of(loopback(80)), lookup.getNow());
        } finally {
            group.close();
            eventExecutor.shutdownGracefully(0, 0, TimeUnit.SECONDS);
        }
    }

    @Test
    void aPendingLookupWithinItsWaitRuns() {
        var ran = new AtomicBoolean();
        Promise<Object> promise = ImmediateEventExecutor.INSTANCE.newPromise();

        new PolicyAddressResolverGroup.PendingLookup(promise, "example.com", Duration.ofSeconds(10), System.nanoTime(), () -> ran.set(true)).run();

        assertTrue(ran.get());
        assertFalse(promise.isDone());
    }

    @Test
    void aPendingLookupWithoutLimitRunsHoweverLongItWaited() {
        var ran = new AtomicBoolean();
        Promise<Object> promise = ImmediateEventExecutor.INSTANCE.newPromise();

        new PolicyAddressResolverGroup.PendingLookup(promise, "example.com", null, System.nanoTime() - TimeUnit.HOURS.toNanos(1), () -> ran.set(true)).run();

        assertTrue(ran.get());
    }

    @Test
    void aPendingLookupPastItsWaitFailsWithoutRunning() {
        var ran = new AtomicBoolean();
        Promise<Object> promise = ImmediateEventExecutor.INSTANCE.newPromise();

        new PolicyAddressResolverGroup.PendingLookup(promise, "example.com", Duration.ofSeconds(1), System.nanoTime() - TimeUnit.SECONDS.toNanos(2), () -> ran.set(true)).run();

        assertFalse(ran.get());
        var failure = assertInstanceOf(HttpClientException.class, promise.cause());
        assertEquals("The address lookup for example.com waited more than PT1S for a lookup worker and was dropped", failure.getMessage());
    }

    @Test
    void aPendingLookupWhoseConnectionIsDoneIsNotRun() {
        var ran = new AtomicBoolean();
        Promise<Object> promise = ImmediateEventExecutor.INSTANCE.newPromise();
        promise.cancel(false);

        new PolicyAddressResolverGroup.PendingLookup(promise, "example.com", null, System.nanoTime(), () -> ran.set(true)).run();

        assertFalse(ran.get());
    }

    @Test
    void aFullQueueIsLoggedAtMostOncePerIntervalWithTheNumberOfRefusals() throws InterruptedException {
        occupyAllWorkers();
        for (int i = 0; i < 64; i++) {
            executor.execute(() -> { });
        }
        var logger = (Logger) LoggerFactory.getLogger(PolicyAddressResolverGroup.class);
        var events = new ListAppender<ILoggingEvent>();
        events.start();
        logger.addAppender(events);
        var clock = new AtomicLong();
        EventExecutor eventExecutor = new DefaultEventExecutor();
        var group = new PolicyAddressResolverGroup(new FixedAnswerResolverGroup(target -> List.of(loopback(target.getPort()))),
            (host, port, addresses) -> { }, () -> executor, null, clock::get);
        try {
            refuse(group, eventExecutor);
            clock.set(PolicyAddressResolverGroup.FULL_QUEUE_WARNING_INTERVAL_NANOS - 1);
            refuse(group, eventExecutor);
            refuse(group, eventExecutor);
            clock.set(PolicyAddressResolverGroup.FULL_QUEUE_WARNING_INTERVAL_NANOS);
            refuse(group, eventExecutor);

            String refusal = "The address lookup for full.example.com was refused";
            // other tests running at the same time may log through the same logger: keep this host only
            List<String> warnings = List.copyOf(events.list).stream()
                .filter(event -> event.getLevel() == Level.WARN && event.getFormattedMessage().startsWith(refusal))
                .map(event -> event.getFormattedMessage().substring(event.getFormattedMessage().lastIndexOf(" (")))
                .toList();
            assertEquals(List.of(" (1 lookups refused since the last warning)", " (3 lookups refused since the last warning)"), warnings);
        } finally {
            logger.detachAppender(events);
            group.close();
            eventExecutor.shutdownGracefully(0, 0, TimeUnit.SECONDS);
        }
    }

    private static void refuse(PolicyAddressResolverGroup group, EventExecutor eventExecutor) throws InterruptedException {
        Future<List<InetSocketAddress>> lookup = group.getResolver(eventExecutor)
            .resolveAll(InetSocketAddress.createUnresolved("full.example.com", 80));
        assertTrue(lookup.await(10, TimeUnit.SECONDS));
        assertInstanceOf(RejectedExecutionException.class, lookup.cause().getCause());
    }

    private <T> Future<T> withResolver(Function<InetSocketAddress, List<? extends SocketAddress>> answers,
                                       HttpClientAddressPolicy policy,
                                       Function<AddressResolver<InetSocketAddress>, Future<T>> lookup) throws InterruptedException {
        EventExecutor eventExecutor = new DefaultEventExecutor();
        var group = new PolicyAddressResolverGroup(new FixedAnswerResolverGroup(answers), policy, () -> executor, null);
        try {
            Future<T> result = lookup.apply(group.getResolver(eventExecutor));
            assertTrue(result.await(10, TimeUnit.SECONDS));
            return result;
        } finally {
            group.close();
            eventExecutor.shutdownGracefully(0, 0, TimeUnit.SECONDS);
        }
    }

    private static InetSocketAddress loopback(int port) {
        return new InetSocketAddress(InetAddress.getLoopbackAddress(), port);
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

    private static final class FixedAnswerResolverGroup extends AddressResolverGroup<InetSocketAddress> {
        private final Function<InetSocketAddress, List<? extends SocketAddress>> answers;

        FixedAnswerResolverGroup(Function<InetSocketAddress, List<? extends SocketAddress>> answers) {
            this.answers = answers;
        }

        @Override
        protected AddressResolver<InetSocketAddress> newResolver(EventExecutor executor) {
            return new AbstractAddressResolver<>(executor) {
                @Override
                protected boolean doIsResolved(InetSocketAddress address) {
                    return false;
                }

                @Override
                protected void doResolve(InetSocketAddress address, Promise<InetSocketAddress> promise) {
                    promise.setFailure(new UnsupportedOperationException());
                }

                @Override
                @SuppressWarnings("unchecked")
                protected void doResolveAll(InetSocketAddress address, Promise<List<InetSocketAddress>> promise) {
                    try {
                        promise.setSuccess((List<InetSocketAddress>) answers.apply(address));
                    } catch (RuntimeException e) {
                        promise.setFailure(e);
                    }
                }
            };
        }
    }
}

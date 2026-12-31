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

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.micronaut.core.execution.DelayedExecutionFlow;
import io.micronaut.core.execution.ExecutionFlow;
import io.micronaut.http.client.DefaultHttpClientConfiguration;
import io.micronaut.http.client.HttpClientConfiguration;
import io.micronaut.http.client.ServiceHttpClientConfiguration;
import io.micronaut.http.client.exceptions.ConcurrencyLimitExceededException;
import io.micronaut.runtime.ApplicationConfiguration;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

class PermitHandOffTest {

    private final ClientConcurrencyLimiter limiter = new ClientConcurrencyLimiter("svc", 1);

    @Test
    void anImmediateSelectionKeepsThePermit() {
        Runnable permit = acquire();
        ExecutionFlow<String> flow = PermitHandOff.handOff(ExecutionFlow.just("instance"), permit, ignored -> { });
        Assertions.assertEquals("instance", flow.tryCompleteValue());
        Assertions.assertEquals(1, limiter.getInFlight());
        permit.run();
    }

    @Test
    void anImmediateFailureGivesThePermitBack() {
        Runnable permit = acquire();
        ExecutionFlow<String> flow = PermitHandOff.handOff(ExecutionFlow.error(new IllegalStateException("no instance")), permit, ignored -> { });
        Assertions.assertInstanceOf(IllegalStateException.class, flow.tryCompleteError());
        Assertions.assertEquals(0, limiter.getInFlight());
    }

    @Test
    void aLaterSelectionKeepsThePermit() throws Exception {
        Runnable permit = acquire();
        DelayedExecutionFlow<String> selection = DelayedExecutionFlow.create();
        CompletableFuture<String> result = PermitHandOff.handOff(selection, permit, ignored -> { }).toCompletableFuture();
        selection.complete("instance");
        Assertions.assertEquals("instance", result.get(5, TimeUnit.SECONDS));
        Assertions.assertEquals(1, limiter.getInFlight());
        permit.run();
    }

    @Test
    void aLaterFailureGivesThePermitBack() {
        Runnable permit = acquire();
        DelayedExecutionFlow<String> selection = DelayedExecutionFlow.create();
        CompletableFuture<String> result = PermitHandOff.handOff(selection, permit, ignored -> { }).toCompletableFuture();
        selection.completeExceptionally(new IllegalStateException("no instance"));
        Assertions.assertTrue(result.isCompletedExceptionally());
        Assertions.assertEquals(0, limiter.getInFlight());
    }

    @Test
    void aCancellationBeforeTheSelectionGivesThePermitBackAndReleasesTheLateSelection() {
        Runnable permit = acquire();
        DelayedExecutionFlow<String> selection = DelayedExecutionFlow.create();
        List<String> released = new ArrayList<>();
        ExecutionFlow<String> flow = PermitHandOff.handOff(selection, permit, released::add);
        flow.cancel();
        Assertions.assertEquals(0, limiter.getInFlight());
        Assertions.assertTrue(selection.isCancelled());
        // a future the cancellation could not stop completes anyway: the selection is released
        selection.complete("late");
        Assertions.assertEquals(List.of("late"), released);
        Assertions.assertEquals(0, limiter.getInFlight());
    }

    @Test
    void theExceptionNamesTheLimiter() {
        ConcurrencyLimitExceededException e = new ConcurrencyLimitExceededException("svc", "over the cap");
        Assertions.assertEquals("svc", e.getLimiterName());
        Assertions.assertEquals("over the cap", e.getMessage());
    }

    @Test
    void aNegativeCapIsRejected() {
        ServiceHttpClientConfiguration configuration = new ServiceHttpClientConfiguration("svc", null, null, new ApplicationConfiguration());
        Assertions.assertThrows(IllegalArgumentException.class, () -> configuration.setMaxConcurrentRequests(-1));
        configuration.setMaxConcurrentRequests(0);
        Assertions.assertNull(configuration.getConcurrencyLimiter());
    }

    @Test
    void theCapCannotChangeOnceLookedUp() {
        ServiceHttpClientConfiguration configuration = new ServiceHttpClientConfiguration("svc", null, null, new ApplicationConfiguration());
        configuration.setMaxConcurrentRequests(1);
        ClientConcurrencyLimiter first = configuration.getConcurrencyLimiter();
        Assertions.assertSame(first, configuration.getConcurrencyLimiter());
        // a change is ignored, as it would be when a configuration refresh binds it
        configuration.setMaxConcurrentRequests(0);
        configuration.setMaxConcurrentRequests(2);
        Assertions.assertEquals(1, configuration.getMaxConcurrentRequests());
        Assertions.assertSame(first, configuration.getConcurrencyLimiter());
        configuration.setMaxConcurrentRequests(1); // the same value is fine

        ServiceHttpClientConfiguration disabled = new ServiceHttpClientConfiguration("off", null, null, new ApplicationConfiguration());
        Assertions.assertNull(disabled.getConcurrencyLimiter());
        disabled.setMaxConcurrentRequests(1);
        Assertions.assertEquals(0, disabled.getMaxConcurrentRequests());
        Assertions.assertNull(disabled.getConcurrencyLimiter());
    }

    @Test
    void theLimitOfAnyConfigurationCannotChangeOnceLookedUp() {
        DefaultHttpClientConfiguration configuration = new DefaultHttpClientConfiguration();
        configuration.setMaxConcurrentRequests(1);
        ClientConcurrencyLimiter limiter = configuration.getConcurrencyLimiter();
        Assertions.assertNotNull(limiter);
        Assertions.assertEquals("default", limiter.getName());
        configuration.setMaxConcurrentRequests(2); // ignored
        Assertions.assertEquals(1, configuration.getMaxConcurrentRequests());
        configuration.setMaxConcurrentRequests(1); // the same value is fine
        Assertions.assertSame(limiter, configuration.getConcurrencyLimiter());
    }

    @Test
    void aCopyInheritsTheLimitWithALimiterOfItsOwn() {
        DefaultHttpClientConfiguration defaults = new DefaultHttpClientConfiguration();
        defaults.setMaxConcurrentRequests(2);
        ClientConcurrencyLimiter shared = defaults.getConcurrencyLimiter();
        Assertions.assertNotNull(shared);

        ServiceHttpClientConfiguration inherited = service("inherited", defaults);
        Assertions.assertEquals(2, inherited.getMaxConcurrentRequests());
        ClientConcurrencyLimiter own = inherited.getConcurrencyLimiter();
        Assertions.assertNotNull(own);
        Assertions.assertNotSame(shared, own);
        Assertions.assertEquals("inherited", own.getName());

        // the original was looked up, the copy was not: the copy can still change its limit
        ServiceHttpClientConfiguration overridden = service("overridden", defaults);
        overridden.setMaxConcurrentRequests(5);
        Assertions.assertEquals(5, overridden.getConcurrencyLimiter().getMaxConcurrent());
        Assertions.assertEquals(2, shared.getMaxConcurrent());
    }

    @Test
    void theLimitCannotBeDisabledOnceLookedUpAndCannotBeNegative() {
        DefaultHttpClientConfiguration configuration = new DefaultHttpClientConfiguration();
        Assertions.assertThrows(IllegalArgumentException.class, () -> configuration.setMaxConcurrentRequests(-1));
        configuration.setMaxConcurrentRequests(3);
        Assertions.assertNotNull(configuration.getConcurrencyLimiter());
        configuration.setMaxConcurrentRequests(0); // ignored
        Assertions.assertEquals(3, configuration.getMaxConcurrentRequests());
        Assertions.assertEquals(3, configuration.getConcurrencyLimiter().getMaxConcurrent());
    }

    @Test
    void theCopyConstructorCopiesTheLimitButNotTheLimiter() {
        DefaultHttpClientConfiguration original = new DefaultHttpClientConfiguration();
        original.setMaxConcurrentRequests(2);
        ClientConcurrencyLimiter shared = original.getConcurrencyLimiter();
        Assertions.assertNotNull(shared);

        HttpClientConfiguration inherited = new CopiedConfiguration(original);
        Assertions.assertEquals(2, inherited.getMaxConcurrentRequests());
        ClientConcurrencyLimiter own = inherited.getConcurrencyLimiter();
        Assertions.assertNotNull(own);
        Assertions.assertNotSame(shared, own);
        Assertions.assertEquals(2, own.getMaxConcurrent());

        // the original is fixed, its copy is not
        HttpClientConfiguration changed = new CopiedConfiguration(original);
        changed.setMaxConcurrentRequests(5);
        Assertions.assertEquals(5, changed.getConcurrencyLimiter().getMaxConcurrent());
        Assertions.assertEquals(2, shared.getMaxConcurrent());
    }

    @Test
    void concurrentLookupsShareOneLimiter() throws Exception {
        DefaultHttpClientConfiguration configuration = new DefaultHttpClientConfiguration();
        configuration.setMaxConcurrentRequests(1);
        int threads = 32;
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(threads);
        try {
            List<Future<ClientConcurrencyLimiter>> lookups = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                lookups.add(executor.submit(() -> {
                    start.await();
                    return configuration.getConcurrencyLimiter();
                }));
            }
            start.countDown();
            Set<ClientConcurrencyLimiter> limiters = Collections.newSetFromMap(new IdentityHashMap<>());
            for (Future<ClientConcurrencyLimiter> lookup : lookups) {
                limiters.add(lookup.get(30, TimeUnit.SECONDS));
            }
            Assertions.assertEquals(1, limiters.size());
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void aCapRejectionIsUnprocessed() {
        Assertions.assertTrue(io.micronaut.http.client.exceptions.UnprocessedRequestException.isUnprocessed(
            new ConcurrencyLimitExceededException("svc", "over the cap")));
    }

    /** A configuration built with the copy constructor of {@link HttpClientConfiguration}. */
    private static final class CopiedConfiguration extends HttpClientConfiguration {
        private final ConnectionPoolConfiguration connectionPoolConfiguration = new ConnectionPoolConfiguration();

        CopiedConfiguration(HttpClientConfiguration copy) {
            super(copy);
        }

        @Override
        public ConnectionPoolConfiguration getConnectionPoolConfiguration() {
            return connectionPoolConfiguration;
        }
    }

    @Test
    void aServiceThatDisablesTheLimitLogsTheLimitOfTheConfigurationItReplaces() {
        DefaultHttpClientConfiguration limited = new DefaultHttpClientConfiguration();
        limited.setMaxConcurrentRequests(3);
        ServiceHttpClientConfiguration disabling = service("disabling", new DefaultHttpClientConfiguration());
        DefaultHttpClientConfiguration inheritedLimit = new DefaultHttpClientConfiguration();
        inheritedLimit.setMaxConcurrentRequests(2);
        ServiceHttpClientConfiguration limiting = service("limiting", inheritedLimit);

        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        Logger logger = (Logger) LoggerFactory.getLogger(PermitHandOff.class);
        logger.addAppender(appender);
        try {
            Assertions.assertNull(PermitHandOff.serviceLimiter(disabling, limited));
            Assertions.assertEquals(1, appender.list.size());
            ILoggingEvent event = appender.list.get(0);
            Assertions.assertEquals(Level.INFO, event.getLevel());
            Assertions.assertEquals("The limit of 3 for max-concurrent-requests of " + DefaultHttpClientConfiguration.class.getName()
                + " does not apply to a client of the service [disabling]: the service sets max-concurrent-requests to 0, which disables the limit for all its clients.",
                event.getFormattedMessage());

            // nothing is replaced: no log line
            Assertions.assertNull(PermitHandOff.serviceLimiter(disabling, disabling));
            Assertions.assertNull(PermitHandOff.serviceLimiter(disabling, new DefaultHttpClientConfiguration()));
            ClientConcurrencyLimiter serviceLimiter = limiting.getConcurrencyLimiter();
            Assertions.assertNotNull(serviceLimiter);
            Assertions.assertSame(serviceLimiter, PermitHandOff.serviceLimiter(limiting, limited));
            Assertions.assertEquals(1, appender.list.size());
        } finally {
            logger.detachAppender(appender);
        }
    }

    private static ServiceHttpClientConfiguration service(String id, DefaultHttpClientConfiguration defaults) {
        // the constructor the bean context uses: the service copies the default configuration
        return new ServiceHttpClientConfiguration(id, null, null, null, null, null, defaults);
    }

    private Runnable acquire() {
        Runnable permit = limiter.tryAcquire();
        Assertions.assertNotNull(permit);
        return permit;
    }
}

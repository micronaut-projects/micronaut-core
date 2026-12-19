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
package io.micronaut.inject;

import io.micronaut.core.annotation.Internal;
import io.micronaut.core.annotation.UsedByGeneratedCode;
import io.micronaut.core.execution.CompletableFutureExecutionFlow;
import io.micronaut.core.execution.ExecutionFlow;
import io.micronaut.core.execution.ImperativeExecutionFlow;
import io.micronaut.core.util.ExceptionUtils;
import org.jspecify.annotations.Nullable;
import org.reactivestreams.Publisher;
import org.reactivestreams.Subscriber;
import org.reactivestreams.Subscription;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;

/**
 * Waits for the lifecycle callbacks of a bean, such as its {@code @PostConstruct} and {@code @PreDestroy} methods, that
 * complete asynchronously: a callback may return a {@link CompletionStage}, or a {@link Publisher}, such as a Reactor
 * {@code Mono}, which is done once it terminates. The callbacks run in order, each once the one before it completed, and the phase is
 * done once the last one is: a bean is initialized once its {@code @PostConstruct} methods have completed, and
 * destroyed once its {@code @PreDestroy} methods have.
 *
 * <p>Their completion is an {@link ExecutionFlow}, which a callback that completes at once resolves without waiting.
 * The lookup or lifecycle call that runs them waits for one that has not completed: the synchronous ones wait on the
 * calling thread, and their asynchronous counterparts, such as
 * {@link io.micronaut.context.BeanContext#getBeanAsync(Class)} and {@link io.micronaut.context.LifeCycle#stopAsync()},
 * on a virtual thread, which waiting parks without holding a platform thread.</p>
 *
 * @author Matthew de Detrich
 * @since 5.4.0
 */
@Internal
@UsedByGeneratedCode
public final class AsyncLifecycle {

    /**
     * {@link Publisher}, or {@code null} when Reactive Streams is not on the classpath.
     */
    private static final @Nullable Class<?> PUBLISHER;

    static {
        Class<?> publisher;
        try {
            publisher = Publisher.class;
        } catch (NoClassDefFoundError e) {
            publisher = null;
        }
        PUBLISHER = publisher;
    }

    private AsyncLifecycle() {
    }

    /**
     * Waits for what a lifecycle method returned to complete, for a caller that cannot suspend, and throws its failure
     * as it was thrown: a {@link CompletionStage} until it completes, a {@link Publisher} until it terminates, whatever
     * values it emits before. Anything else is complete already. Called after each lifecycle method declared to
     * complete asynchronously, so the next one runs, and resolves its arguments, once it completed.
     *
     * @param result What the method returned
     */
    public static void await(@Nullable Object result) {
        join(toFlow(result));
    }

    /**
     * The completion of what a lifecycle method returned: that of a {@link CompletionStage}, or the termination of a
     * {@link Publisher}, whose values are ignored; one already complete for anything else.
     */
    @SuppressWarnings("unchecked")
    private static ExecutionFlow<@Nullable Object> toFlow(@Nullable Object result) {
        if (result instanceof CompletionStage<?> stage) {
            return CompletableFutureExecutionFlow.just((CompletionStage<@Nullable Object>) stage);
        }
        if (PUBLISHER != null && PUBLISHER.isInstance(result)) {
            return CompletableFutureExecutionFlow.just(Termination.of((Publisher<?>) result));
        }
        return ExecutionFlow.just(result);
    }

    private static void join(ExecutionFlow<?> flow) {
        ImperativeExecutionFlow<?> complete = flow.tryComplete();
        if (complete != null) {
            Throwable error = complete.getError();
            if (error != null) {
                throw ExceptionUtils.<RuntimeException, RuntimeException>sneakyThrow(error);
            }
            return;
        }
        try {
            flow.toCompletableFuture().join();
        } catch (CompletionException e) {
            throw ExceptionUtils.<RuntimeException, RuntimeException>sneakyThrow(e.getCause() == null ? e : e.getCause());
        }
    }

    /**
     * Subscribes to a publisher and completes once it terminates: with {@code null} when it completes, whatever values
     * it emitted before, or exceptionally with its error. A lifecycle method returning a publisher is done once the
     * publisher is, so a failure after a value still fails the phase.
     */
    private static final class Termination extends CompletableFuture<@Nullable Object> implements Subscriber<Object> {

        static CompletableFuture<@Nullable Object> of(Publisher<?> publisher) {
            Termination termination = new Termination();
            publisher.subscribe(termination);
            return termination;
        }

        private boolean subscribed;

        @Override
        public void onSubscribe(Subscription subscription) {
            if (subscribed) {
                // Reactive Streams rule 2.5: a second subscription is cancelled
                subscription.cancel();
                return;
            }
            subscribed = true;
            subscription.request(Long.MAX_VALUE);
        }

        @Override
        public void onNext(Object value) {
            // the values are not the completion: the termination is
        }

        @Override
        public void onError(Throwable throwable) {
            completeExceptionally(throwable);
        }

        @Override
        public void onComplete() {
            complete(null);
        }
    }
}

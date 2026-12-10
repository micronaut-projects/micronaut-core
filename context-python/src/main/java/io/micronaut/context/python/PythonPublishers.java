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
package io.micronaut.context.python;

import io.micronaut.core.annotation.Internal;
import io.micronaut.core.async.propagation.ReactorPropagation;
import io.micronaut.core.async.publisher.Publishers;
import io.micronaut.core.propagation.PropagatedContext;
import io.micronaut.core.reflect.ClassUtils;
import io.micronaut.core.util.SupplierUtil;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.reactivestreams.Publisher;
import org.reactivestreams.Subscriber;
import org.reactivestreams.Subscription;
import reactor.core.CoreSubscriber;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.util.context.Context;
import reactor.util.context.ContextView;

/**
 * Publisher adapters of the Python bridge that keep the reactive context of the subscriber. The
 * Reactor context (a reactive transaction status, the propagated context of an HTTP request) flows
 * from the subscriber up to the source through Reactor subscribers only, so every adapter here is a
 * Reactor operator when Reactor is on the class path; without Reactor no such context exists and the
 * plain Reactive Streams adapters are used.
 *
 * @since 5.2.0
 */
@Internal
public final class PythonPublishers {

    private static final boolean REACTOR_AVAILABLE = ClassUtils.isPresent("reactor.core.publisher.Mono", PythonPublishers.class.getClassLoader());

    private PythonPublishers() {
    }

    /**
     * Map the items of a publisher Python code returned. {@link Publishers#map(Publisher, Function)}
     * wraps the subscriber in a plain Reactive Streams subscriber, so a source such as
     * {@code Mono.deferContextual} or a {@code MANDATORY} transaction would see an empty Reactor
     * context; here a {@code Mono} stays a {@code Mono} and the context of the subscriber is kept.
     *
     * @param publisher The source publisher
     * @param mapper The item mapper
     * @param <T> The source item type
     * @param <R> The mapped item type
     * @return The mapped publisher
     */
    public static <T, R> Publisher<R> map(Publisher<T> publisher, Function<T, R> mapper) {
        if (REACTOR_AVAILABLE) {
            return Reactor.map(publisher, mapper);
        }
        return Publishers.map(publisher, mapper);
    }

    /**
     * Run an action when a publisher completes or fails, before the subscriber receives the signal (for
     * a {@code Mono} with a value, before the value): an operator reading state the action updates sees
     * it updated. A cancelled subscription does not run it. The Reactor context of the subscriber is
     * kept, as {@link #map(Publisher, Function)} keeps it.
     *
     * @param publisher The source publisher
     * @param action The action
     * @param <T> The item type
     * @return The publisher
     * @since 5.3.0
     */
    public static <T> Publisher<T> doOnTerminate(Publisher<T> publisher, Runnable action) {
        if (REACTOR_AVAILABLE) {
            return Reactor.doOnTerminate(publisher, action);
        }
        return subscriber -> publisher.subscribe(new TerminateSubscriber<>(subscriber, action));
    }

    /**
     * A publisher that starts a deferred computation (a Python coroutine) when it is first
     * subscribed, in the reactive context of that subscriber, and shares the result with every
     * subscriber: a cancelled subscription does not cancel the shared future, so a later subscriber
     * (a {@code timeout().retry()}) still receives the result.
     *
     * @param starter Starts the computation in the given context; its future completes with
     *                {@code null} for no result
     * @return The publisher, empty when the computation's result is {@code null}
     */
    public static Publisher<Object> deferred(Function<PythonReactiveContext, CompletableFuture<@Nullable Object>> starter) {
        if (REACTOR_AVAILABLE) {
            return Reactor.deferred(starter);
        }
        Supplier<CompletableFuture<@Nullable Object>> started = SupplierUtil.memoized(() -> starter.apply(new PythonReactiveContext(null, PropagatedContext.getOrEmpty())));
        // each subscriber cancels a copy, never the shared future
        return Publishers.fromCompletableFuture(() -> started.get().copy());
    }

    /**
     * The reactive context of a subscriber: its Reactor context, when it is a Reactor subscriber, and
     * the propagated context found there or else the one of the subscribing thread.
     *
     * @param subscriber The subscriber
     * @return The reactive context, or {@code null} when the subscriber has neither
     */
    static @Nullable PythonReactiveContext subscriberContext(Subscriber<?> subscriber) {
        if (REACTOR_AVAILABLE) {
            return Reactor.subscriberContext(subscriber);
        }
        return PropagatedContext.find()
            .map(propagatedContext -> new PythonReactiveContext(null, propagatedContext))
            .orElse(null);
    }

    /**
     * A Reactor context carrying the given propagated context, for a task that inherits the Reactor
     * context of an enclosing task but runs in the propagated context of its caller: the propagated
     * context a publisher finds in the Reactor context of its subscriber must be the one of the
     * thread that subscribes, not the one of the enclosing subscription.
     *
     * @param reactorContext The inherited Reactor context
     * @param propagatedContext The propagated context of the task
     * @return The Reactor context with the propagated context written into it
     */
    static Object withPropagatedContext(Object reactorContext, PropagatedContext propagatedContext) {
        if (REACTOR_AVAILABLE) {
            return Reactor.withPropagatedContext(reactorContext, propagatedContext);
        }
        return reactorContext;
    }

    /**
     * Subscribe to a publisher within a reactive context: the propagated context is in scope during
     * the subscription and the Reactor context is written above the subscriber, so the source sees
     * both.
     *
     * @param publisher The publisher
     * @param subscriber The subscriber
     * @param reactiveContext The reactive context, or {@code null} for a plain subscription
     */
    public static void subscribe(Publisher<?> publisher, Subscriber<Object> subscriber, @Nullable PythonReactiveContext reactiveContext) {
        if (reactiveContext == null) {
            subscribeUnchecked(publisher, subscriber);
            return;
        }
        Object reactorContext = reactiveContext.reactorContext();
        reactiveContext.propagatedContext().propagate(() -> {
            if (REACTOR_AVAILABLE && reactorContext != null) {
                Reactor.subscribe(publisher, subscriber, reactorContext);
            } else {
                subscribeUnchecked(publisher, subscriber);
            }
        });
    }

    @SuppressWarnings("unchecked")
    private static void subscribeUnchecked(Publisher<?> publisher, Subscriber<Object> subscriber) {
        ((Publisher<Object>) publisher).subscribe(subscriber);
    }

    /**
     * The Reactor adapters, only touched when Reactor is on the class path.
     */
    private static final class Reactor {

        private Reactor() {
        }

        static <T, R> Publisher<R> map(Publisher<T> publisher, Function<T, R> mapper) {
            if (publisher instanceof Mono<T> mono) {
                return mono.map(mapper);
            }
            return Flux.from(publisher).map(mapper);
        }

        static <T> Publisher<T> doOnTerminate(Publisher<T> publisher, Runnable action) {
            if (publisher instanceof Mono<T> mono) {
                return mono.doOnTerminate(action);
            }
            return Flux.from(publisher).doOnTerminate(action);
        }

        static Publisher<Object> deferred(Function<PythonReactiveContext, CompletableFuture<@Nullable Object>> starter) {
            Started started = new Started();
            // suppressCancel: the future is shared with every subscriber, one cancelling must not fail the others
            return Mono.deferContextual(contextView -> Mono.fromFuture(started.get(contextView, starter), true));
        }

        @SuppressWarnings("unchecked")
        static void subscribe(Publisher<?> publisher, Subscriber<Object> subscriber, Object reactorContext) {
            Context context = (Context) reactorContext;
            if (publisher instanceof Mono<?> mono) {
                ((Mono<Object>) mono).contextWrite(context).subscribe(subscriber);
            } else {
                ((Flux<Object>) Flux.from(publisher)).contextWrite(context).subscribe(subscriber);
            }
        }

        static @Nullable PythonReactiveContext subscriberContext(Subscriber<?> subscriber) {
            ContextView contextView = subscriber instanceof CoreSubscriber<?> coreSubscriber ? coreSubscriber.currentContext() : Context.empty();
            PropagatedContext propagatedContext = ReactorPropagation.findPropagatedContext(contextView)
                .orElseGet(PropagatedContext::getOrEmpty);
            if (contextView.isEmpty() && propagatedContext.isEmpty()) {
                // nothing to carry: the generator's tasks run as they did without a context
                return null;
            }
            return new PythonReactiveContext(contextView.isEmpty() ? null : Context.of(contextView), propagatedContext);
        }

        static Object withPropagatedContext(Object reactorContext, PropagatedContext propagatedContext) {
            return ReactorPropagation.addPropagatedContext((Context) reactorContext, propagatedContext);
        }

        /**
         * The future of the first subscriber, shared with the later ones.
         */
        private static final class Started {
            private @Nullable CompletableFuture<@Nullable Object> future;

            private static PythonReactiveContext reactiveContext(ContextView contextView) {
                PropagatedContext propagatedContext = ReactorPropagation.findPropagatedContext(contextView)
                    .orElseGet(PropagatedContext::getOrEmpty);
                return new PythonReactiveContext(Context.of(contextView), propagatedContext);
            }

            synchronized CompletableFuture<@Nullable Object> get(ContextView contextView, Function<PythonReactiveContext, CompletableFuture<@Nullable Object>> starter) {
                if (future == null) {
                    future = starter.apply(reactiveContext(contextView));
                }
                return future;
            }
        }
    }

    /**
     * Runs an action before passing a terminal signal on, without Reactor.
     *
     * @param <T> The item type
     */
    private static final class TerminateSubscriber<T> implements Subscriber<T> {
        private final Subscriber<? super T> actual;
        private final Runnable action;

        TerminateSubscriber(Subscriber<? super T> actual, Runnable action) {
            this.actual = actual;
            this.action = action;
        }

        @Override
        public void onSubscribe(Subscription subscription) {
            actual.onSubscribe(subscription);
        }

        @Override
        public void onNext(T item) {
            actual.onNext(item);
        }

        @Override
        public void onError(Throwable throwable) {
            try {
                action.run();
            } catch (RuntimeException e) {
                throwable.addSuppressed(e);
            }
            actual.onError(throwable);
        }

        @Override
        public void onComplete() {
            try {
                action.run();
            } catch (RuntimeException e) {
                actual.onError(e);
                return;
            }
            actual.onComplete();
        }
    }
}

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
package io.micronaut.context.typescript;

import io.micronaut.core.annotation.Internal;
import io.micronaut.core.async.propagation.ReactorPropagation;
import io.micronaut.core.propagation.PropagatedContext;
import org.jspecify.annotations.Nullable;
import org.reactivestreams.Subscriber;
import org.reactivestreams.Subscription;
import reactor.core.CoreSubscriber;
import reactor.util.context.Context;

/**
 * Carries the propagated context through the context of Reactor. A publisher of Reactor has a context that goes from
 * the subscriber to what it subscribes to, and is not bound to a thread: Java keeps a reactive transaction there. An
 * async generator runs with the propagated context its subscriber has in it, and what JavaScript awaits or iterates is
 * subscribed to with the propagated context of the call. Reactor may be absent.
 */
@Internal
final class JsReactorContext {

    private static final boolean PRESENT = isPresent();

    private JsReactorContext() {
    }

    /**
     * @param subscriber A subscriber
     * @return The propagated context that what it subscribes to runs with: the one in its context of Reactor, or that
     *     of the calling thread, or {@code null} where there is none to carry
     */
    static @Nullable PropagatedContext of(Subscriber<?> subscriber) {
        PropagatedContext found = PRESENT ? Reactor.find(subscriber) : null;
        return found != null ? found : JsPropagation.current();
    }

    /**
     * @param subscriber A subscriber
     * @param context The propagated context of the call that subscribes, or {@code null} for none
     * @param <T> The type of an item
     * @return A subscriber that gives the context to a publisher of Reactor, or the subscriber itself
     */
    static <T> Subscriber<T> with(Subscriber<T> subscriber, @Nullable PropagatedContext context) {
        return PRESENT && context != null ? new Reactor.Contextual<>(subscriber, Reactor.contextOf(context)) : subscriber;
    }

    private static boolean isPresent() {
        try {
            Reactor.contextOf(PropagatedContext.empty());
            return true;
        } catch (NoClassDefFoundError e) {
            return false;
        }
    }

    // Loaded where Reactor is present alone
    private static final class Reactor {

        private Reactor() {
        }

        static @Nullable PropagatedContext find(Subscriber<?> subscriber) {
            return subscriber instanceof CoreSubscriber<?> core
                ? ReactorPropagation.findPropagatedContext(core.currentContext()).filter(context -> !context.isEmpty()).orElse(null) : null;
        }

        static Context contextOf(PropagatedContext context) {
            return ReactorPropagation.addPropagatedContext(Context.empty(), context);
        }

        /**
         * A subscriber with a context.
         *
         * @param subscriber The subscriber that is signalled
         * @param currentContext The context
         * @param <T> The type of an item
         */
        private record Contextual<T>(Subscriber<T> subscriber, Context currentContext) implements CoreSubscriber<T> {

            @Override
            public void onSubscribe(Subscription subscription) {
                subscriber.onSubscribe(subscription);
            }

            @Override
            public void onNext(T item) {
                subscriber.onNext(item);
            }

            @Override
            public void onError(Throwable failure) {
                subscriber.onError(failure);
            }

            @Override
            public void onComplete() {
                subscriber.onComplete();
            }
        }
    }
}

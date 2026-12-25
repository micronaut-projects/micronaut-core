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
import io.micronaut.core.propagation.PropagatedContext;
import org.graalvm.polyglot.Value;
import org.graalvm.polyglot.proxy.ProxyExecutable;
import org.graalvm.polyglot.proxy.ProxyObject;
import org.jspecify.annotations.Nullable;
import org.reactivestreams.Publisher;
import org.reactivestreams.Subscriber;
import org.reactivestreams.Subscription;

import java.util.ArrayDeque;
import java.util.Map;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * The Java half of {@code for await (const item of publisher)}: each {@code next()} of the JavaScript iterator
 * requests one item, so the publisher is never ahead of the loop that consumes it, and leaving the loop cancels the
 * subscription. The publisher signals on any thread; every signal is carried to the loop's thread before it touches
 * the state here, which no other thread reads, and in the order the publisher gave them, see {@link JsOrderedTasks}.
 * A call of {@code next()} that nothing has answered yet is something the loop has begun and not finished.
 */
@Internal
final class JsPublisherIterator implements Subscriber<Object> {

    private final JsEventLoop loop;
    private final Publisher<Object> publisher;
    private final @Nullable Function<Object, Object> viewed;
    // the signals of the publisher, which run on the loop in the order they were given
    private final JsOrderedTasks signals;
    // the calls of next() that no item has answered yet
    private final ArrayDeque<Demand> pending = new ArrayDeque<>();
    private @Nullable Subscription subscription;
    private @Nullable Throwable failure;
    private boolean subscribed;
    private boolean done;

    private JsPublisherIterator(JsEventLoop loop, Publisher<Object> publisher, @Nullable Function<Object, Object> viewed) {
        this.loop = loop;
        this.publisher = publisher;
        this.viewed = viewed;
        this.signals = new JsOrderedTasks(loop);
    }

    /**
     * @param loop The loop whose JavaScript iterates
     * @param publisher The publisher. It is subscribed to when the first item is asked for.
     * @param viewed What JavaScript is given for an item, or null where that is the item
     * @return An object with {@code request(onItem, onDone, onError)} and {@code cancel()} for the iterator
     */
    static ProxyObject subscribe(JsEventLoop loop, Publisher<Object> publisher, @Nullable Function<Object, Object> viewed) {
        JsPublisherIterator iterator = new JsPublisherIterator(loop, publisher, viewed);
        return ProxyObject.fromMap(Map.of(
            "request", (ProxyExecutable) arguments -> {
                iterator.request(new Demand(arguments[0], arguments[1], arguments[2], JsPropagation.current()));
                return null;
            },
            "cancel", (ProxyExecutable) arguments -> {
                iterator.cancel();
                return null;
            }));
    }

    private void request(Demand demand) {
        if (failure != null) {
            Throwable reported = failure;
            failure = null;
            done = true;
            demand.failed(reported);
        } else if (done) {
            demand.done();
        } else {
            pending.add(demand);
            // JavaScript awaits the item until a signal answers the call
            loop.began();
            if (!subscribed) {
                subscribed = true;
                try {
                    publisher.subscribe(JsReactorContext.with(this, demand.context()));
                } catch (RuntimeException e) {
                    // a publisher that throws where it is to signal its failure: nothing else would answer
                    done = true;
                    answer(pending.poll(), demanded -> demanded.failed(e));
                    finish();
                }
            } else if (subscription != null) {
                subscription.request(1);
            }
        }
    }

    private void cancel() {
        done = true;
        if (subscription != null) {
            subscription.cancel();
        }
        finish();
    }

    private void finish() {
        Demand demand;
        while ((demand = pending.poll()) != null) {
            answer(demand, Demand::done);
        }
    }

    // Answers a call of next(), which the loop has finished once the answer has run
    private void answer(@Nullable Demand demand, Consumer<Demand> answer) {
        if (demand != null) {
            loop.finishing(() -> answer.accept(demand));
        }
    }

    // Runs a signal on the loop, after those that came before it
    private void signal(Runnable task) {
        try {
            signals.execute(null, task);
        } catch (RejectedExecutionException e) {
            // the loop has ended, and the JavaScript that iterated with it
        }
    }

    @Override
    public void onSubscribe(Subscription s) {
        signal(() -> {
            if (subscription != null) {
                // a subscriber is subscribed once
                s.cancel();
                return;
            }
            subscription = s;
            if (done) {
                s.cancel();
            } else if (!pending.isEmpty()) {
                s.request(pending.size());
            }
        });
    }

    @Override
    public void onNext(Object item) {
        signal(() -> {
            Demand demand = done ? null : pending.poll();
            if (demand == null) {
                return;
            }
            Object converted;
            try {
                converted = JsConversions.dataToJs(loop, viewed == null ? item : viewed.apply(item));
            } catch (RuntimeException e) {
                // an item this loop cannot be handed, such as an object of a class that another loop created: the
                // iteration fails with it, and nothing more is asked of the publisher
                Subscription current = subscription;
                if (current != null) {
                    current.cancel();
                }
                done = true;
                answer(demand, demanded -> demanded.failed(e));
                finish();
                return;
            }
            answer(demand, demanded -> demanded.item(converted));
        });
    }

    @Override
    public void onError(Throwable t) {
        signal(() -> {
            if (done) {
                // cancelled, or failed already: there is nobody left to tell
                return;
            }
            Throwable reported = JsEventLoop.unwrap(t);
            Demand demand = pending.poll();
            if (demand == null) {
                // nothing waits: the next call of next() is told
                failure = reported;
            } else {
                done = true;
                answer(demand, demanded -> demanded.failed(reported));
                finish();
            }
        });
    }

    @Override
    public void onComplete() {
        signal(() -> {
            done = true;
            finish();
        });
    }

    // A call of next(), which continues with the propagated context it was made with: the signal that answers it
    // arrives on a thread of the publisher, whose context is not that of the call
    private record Demand(Value onItem, Value onDone, Value onError, @Nullable PropagatedContext context) {

        void item(@Nullable Object item) {
            JsPropagation.run(context, () -> onItem.executeVoid(item));
        }

        void done() {
            JsPropagation.run(context, () -> onDone.executeVoid());
        }

        void failed(Throwable failure) {
            JsPropagation.run(context, () -> onError.executeVoid(failure));
        }
    }
}

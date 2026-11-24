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

/**
 * The Java half of {@code for await (const item of publisher)}: each {@code next()} of the JavaScript iterator
 * requests one item, so the publisher is never ahead of the loop that consumes it, and leaving the loop cancels the
 * subscription. The publisher signals on any thread; every signal is carried to the loop's thread before it touches
 * the state here, which no other thread reads, and in the order the publisher gave them.
 */
final class JsPublisherIterator implements Subscriber<Object> {

    private final JsEventLoop loop;
    private final Publisher<Object> publisher;
    // the calls of next() that no item has answered yet
    private final ArrayDeque<Demand> pending = new ArrayDeque<>();
    private @Nullable Subscription subscription;
    private @Nullable Throwable failure;
    private boolean subscribed;
    private boolean done;

    private JsPublisherIterator(JsEventLoop loop, Publisher<Object> publisher) {
        this.loop = loop;
        this.publisher = publisher;
    }

    /**
     * @param loop The loop whose JavaScript iterates
     * @param publisher The publisher. It is subscribed to when the first item is asked for.
     * @return An object with {@code request(onItem, onDone, onError)} and {@code cancel()} for the iterator
     */
    static ProxyObject subscribe(JsEventLoop loop, Publisher<Object> publisher) {
        JsPublisherIterator iterator = new JsPublisherIterator(loop, publisher);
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
            demand.onError.executeVoid(reported);
        } else if (done) {
            demand.onDone.executeVoid();
        } else {
            pending.add(demand);
            if (!subscribed) {
                subscribed = true;
                publisher.subscribe(this);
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
            demand.done();
        }
    }

    @Override
    public void onSubscribe(Subscription s) {
        loop.resume(null, () -> {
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
        loop.resume(null, () -> {
            Demand demand = pending.poll();
            if (demand != null) {
                demand.item(JsConversions.dataToJs(loop, item));
            }
        });
    }

    @Override
    public void onError(Throwable t) {
        loop.resume(null, () -> {
            Throwable reported = JsEventLoop.unwrap(t);
            Demand demand = pending.poll();
            if (demand == null) {
                // nothing waits: the next call of next() is told
                failure = reported;
            } else {
                done = true;
                demand.failed(reported);
                finish();
            }
        });
    }

    @Override
    public void onComplete() {
        loop.resume(null, () -> {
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

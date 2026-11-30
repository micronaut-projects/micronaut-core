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

import io.micronaut.context.polyglot.PolyglotValueConverter;
import io.micronaut.core.propagation.PropagatedContext;
import org.graalvm.polyglot.Value;
import org.graalvm.polyglot.proxy.ProxyExecutable;
import org.jspecify.annotations.Nullable;
import org.reactivestreams.Subscriber;
import org.reactivestreams.Subscription;

import java.util.concurrent.CompletableFuture;

/**
 * Publishes what a JavaScript call returned to one subscriber. An async iterable is advanced once for every item
 * requested, so an async generator runs no further than its subscriber asked. A promise or a plain value is the only
 * item, and {@code null} is no item. The state is read on the loop's thread alone: a request or a cancellation made
 * on another thread is carried there first, and the subscriber is signalled there.
 *
 * @param <T> The Java type of an item
 */
final class JsSubscription<T> implements Subscription {

    private final JsEventLoop loop;
    private final Value result;
    private final @Nullable Value iterator;
    private final PolyglotValueConverter<T> converter;
    private final Subscriber<? super T> subscriber;
    // the propagated context of whoever subscribed, which the generator runs with each time it is advanced
    private final @Nullable PropagatedContext context = JsPropagation.current();
    private @Nullable CompletableFuture<T> single;
    private long requested;
    private boolean awaiting;
    // whether the loop was told of a step it computes, which it is told the end of once
    private boolean counted;
    private boolean done;

    JsSubscription(JsEventLoop loop, Value result, @Nullable Value iterator, PolyglotValueConverter<T> converter, Subscriber<? super T> subscriber) {
        this.loop = loop;
        this.result = result;
        this.iterator = iterator;
        this.converter = converter;
        this.subscriber = subscriber;
    }

    void start() {
        if (iterator == null) {
            // the call is already under way: its value is kept until it is asked for
            single = loop.toCompletableFuture(result, converter);
        }
        subscriber.onSubscribe(this);
    }

    @Override
    public void request(long n) {
        loop.resume(context, () -> {
            if (done) {
                return;
            }
            if (n <= 0) {
                fail(new IllegalArgumentException("A subscriber must request a positive number of items, and requested " + n));
                return;
            }
            requested = requested + n < 0 ? Long.MAX_VALUE : requested + n;
            pump();
        });
    }

    @Override
    public void cancel() {
        loop.resume(context, () -> {
            if (!done) {
                done = true;
                // nobody waits for the step any more, whenever it settles
                uncount();
                if (iterator != null && iterator.canInvokeMember("return")) {
                    // lets the finally blocks of a generator run
                    iterator.invokeMember("return");
                }
            }
        });
    }

    private void pump() {
        if (done || awaiting || requested == 0) {
            return;
        }
        awaiting = true;
        if (iterator == null) {
            CompletableFuture<T> value = single;
            if (value != null) {
                value.whenComplete((item, failure) -> loop.resume(context, () -> {
                    if (failure != null) {
                        fail(JsEventLoop.unwrap(failure));
                    } else if (!done) {
                        done = true;
                        if (item != null) {
                            subscriber.onNext(item);
                        }
                        subscriber.onComplete();
                    }
                }));
            }
            return;
        }
        try {
            iterator.invokeMember("next").invokeMember("then",
                (ProxyExecutable) arguments -> {
                    Value step = arguments[0];
                    // not inside this promise job: the subscriber may ask for the next item at once
                    loop.resume(context, () -> {
                        // before the item is handed over: the next step, which that may begin, is counted anew
                        uncount();
                        next(step);
                    });
                    return null;
                },
                (ProxyExecutable) arguments -> {
                    Throwable failure = JsEventLoop.rejection(arguments.length > 0 ? arguments[0] : null);
                    loop.resume(context, () -> {
                        uncount();
                        fail(failure);
                    });
                    return null;
                });
            // the loop computes an item until the step settles, in a task of its own
            counted = true;
            loop.began();
        } catch (Exception e) {
            fail(e);
            fail(e);
        }
    }

    private void next(Value step) {
        awaiting = false;
        if (done) {
            return;
        }
        if (step.getMember("done").asBoolean()) {
            done = true;
            subscriber.onComplete();
            return;
        }
        T item;
        try {
            item = converter.convert(step.getMember("value"));
        } catch (Exception e) {
            fail(e);
            return;
        }
        requested--;
        subscriber.onNext(item);
        pump();
    }

    private void uncount() {
        if (counted) {
            counted = false;
            loop.finished();
        }
    }

    private void fail(Throwable failure) {
        if (!done) {
            done = true;
            subscriber.onError(failure);
        }
    }
}

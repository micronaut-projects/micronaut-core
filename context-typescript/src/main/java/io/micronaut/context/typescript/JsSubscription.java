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
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.propagation.PropagatedContext;
import org.graalvm.polyglot.Value;
import org.graalvm.polyglot.proxy.ProxyExecutable;
import org.jspecify.annotations.Nullable;
import org.reactivestreams.Subscriber;
import org.reactivestreams.Subscription;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.RejectedExecutionException;

/**
 * Publishes what a JavaScript call returned to one subscriber. An async iterable is advanced once for every item
 * requested, so an async generator runs no further than its subscriber asked. A promise or a plain value is the only
 * item, and {@code null} is no item. The state is read on the loop's thread alone: a request or a cancellation made
 * on another thread is carried there first, in the order it was made, see {@link JsOrderedTasks}, and the subscriber
 * is signalled there.
 *
 * @param <T> The Java type of an item
 */
@Internal
final class JsSubscription<T> implements Subscription {

    private final JsEventLoop loop;
    private final Value result;
    private final @Nullable Value iterator;
    private final PolyglotValueConverter<T> converter;
    private final Subscriber<? super T> subscriber;
    // the propagated context of whoever subscribed, which the generator runs with each time it is advanced
    private final @Nullable PropagatedContext context = JsPropagation.current();
    // what is carried to the loop, which runs there in the order it was handed over
    private final JsOrderedTasks tasks;
    private @Nullable CompletableFuture<T> single;
    private long requested;
    private boolean awaiting;
    // whether the loop was told of a step it computes, which it is told the end of once
    private boolean counted;
    private boolean done;
    // the step that is waited for, which fails where the engine did
    private final JsWaitingCalls.Call step = new JsWaitingCalls.Call(context) {
        @Override
        void failed(Throwable failure) {
            onLoop(() -> {
                uncount();
                fail(failure);
            });
        }
    };

    JsSubscription(JsEventLoop loop, Value result, @Nullable Value iterator, PolyglotValueConverter<T> converter, Subscriber<? super T> subscriber) {
        this.loop = loop;
        this.result = result;
        this.iterator = iterator;
        this.converter = converter;
        this.subscriber = subscriber;
        this.tasks = new JsOrderedTasks(loop);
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
        onLoop(() -> {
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
        if (loop.inEventLoop()) {
            // at once: a subscriber that cancels as it is handed an item is not handed, nor computed, another
            cancelled();
        } else {
            onLoop(this::cancelled);
        }
    }

    private void cancelled() {
        if (done) {
            return;
        }
        done = true;
        // nobody waits for the step any more, whenever it settles
        uncount();
        if (iterator != null && iterator.canInvokeMember("return")) {
            // lets the finally blocks of a generator run. What fails there has nobody to tell but the handler of
            // uncaught errors: the subscriber has gone
            try {
                Value returned = iterator.invokeMember("return");
                if (returned != null && returned.canInvokeMember("then")) {
                    returned.invokeMember("then", (ProxyExecutable) arguments -> null, (ProxyExecutable) arguments -> {
                        loop.uncaught(JsEventLoop.rejection(arguments.length > 0 ? arguments[0] : null));
                        return null;
                    });
                }
            } catch (RuntimeException e) {
                loop.uncaught(e);
            }
        }
    }

    private void pump() {
        if (done || awaiting || requested == 0) {
            return;
        }
        awaiting = true;
        if (iterator == null) {
            CompletableFuture<T> value = single;
            if (value != null) {
                value.whenComplete((item, failure) -> {
                    boolean told = onLoop(() -> {
                        if (failure != null) {
                            fail(JsEventLoop.unwrap(failure));
                        } else if (!done) {
                            done = true;
                            if (item != null) {
                                subscriber.onNext(item);
                            }
                            subscriber.onComplete();
                        }
                    });
                    if (!told) {
                        // the loop has closed: the subscriber is told here, as nothing else would
                        subscriber.onError(new RejectedExecutionException("The event loop of the publisher has closed"));
                    }
                });
            }
            return;
        }
        try {
            iterator.invokeMember("next").invokeMember("then",
                (ProxyExecutable) arguments -> {
                    Value given = arguments[0];
                    loop.waitingCalls().remove(step);
                    // not inside this promise job: the subscriber may ask for the next item at once
                    onLoop(() -> {
                        // before the item is handed over: the next step, which that may begin, is counted anew
                        uncount();
                        next(given);
                    });
                    return null;
                },
                (ProxyExecutable) arguments -> {
                    Throwable failure = JsEventLoop.rejection(arguments.length > 0 ? arguments[0] : null);
                    loop.waitingCalls().remove(step);
                    onLoop(() -> {
                        uncount();
                        fail(failure);
                    });
                    return null;
                });
            // the loop computes an item until the step settles, in a task of its own
            counted = true;
            loop.began();
            loop.waitingCalls().add(step);
        } catch (Exception e) {
            fail(e);
        }
    }

    private void next(Value step) {
        awaiting = false;
        if (done) {
            return;
        }
        if (!JsEventLoop.isObject(step)) {
            // as for await says of an iterator whose step is no object
            fail(new IllegalStateException("The iterator of a publisher gave " + step + " as a step, which is not an object"));
            return;
        }
        // a step without done is not done, as for await reads it
        Value finished = step.getMember("done");
        if (finished != null && truthy(finished)) {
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
        if (item == null) {
            // a publisher signals no null item: a stream of Java ends there, as one of Reactor does
            fail(new NullPointerException("The async iterable published null or undefined as an item, which a publisher of Java cannot publish"));
            return;
        }
        requested--;
        subscriber.onNext(item);
        pump();
    }

    // What JavaScript takes for true: the boolean itself, a number other than zero and NaN, a string that is not
    // empty, and any object
    private static boolean truthy(Value value) {
        if (value.isNull()) {
            return false;
        }
        if (value.isBoolean()) {
            return value.asBoolean();
        }
        if (value.isNumber()) {
            double number = value.asDouble();
            return number != 0 && !Double.isNaN(number);
        }
        if (value.isString()) {
            return !value.asString().isEmpty();
        }
        return true;
    }

    // Runs a task on the loop, after what was handed over before it
    private boolean onLoop(Runnable task) {
        try {
            tasks.execute(context, task);
            return true;
        } catch (RejectedExecutionException e) {
            // the loop has closed, and what ran on it
            return false;
        }
    }

    private void uncount() {
        if (counted) {
            counted = false;
            loop.waitingCalls().remove(step);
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

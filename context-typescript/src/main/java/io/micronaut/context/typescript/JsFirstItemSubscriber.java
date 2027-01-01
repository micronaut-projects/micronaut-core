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
import org.jspecify.annotations.Nullable;
import org.reactivestreams.Publisher;
import org.reactivestreams.Subscriber;
import org.reactivestreams.Subscription;

import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

/**
 * Settles a promise with the first item of a publisher: one item is requested and the subscription is cancelled when
 * it arrives. The publisher signals on any thread; the promise is settled on the loop's thread, once, by the first
 * signal that settles it.
 */
@Internal
final class JsFirstItemSubscriber implements Subscriber<Object> {

    private final JsEventLoop loop;
    // the propagated context of the call that awaits, which continues with it
    private final @Nullable PropagatedContext context;
    private final @Nullable Function<Object, Object> viewed;
    private final Value resolve;
    private final Value reject;
    private final AtomicBoolean settled = new AtomicBoolean();
    private final AtomicReference<@Nullable Subscription> subscription = new AtomicReference<>();

    /**
     * To be created on the loop's thread, which awaits the item from then on: it is subscribed with
     * {@link #subscribeTo}.
     *
     * @param loop The loop
     * @param context The propagated context of the call that awaits
     * @param viewed What JavaScript is given for the item, or null where that is the item
     * @param resolve What resolves the promise
     * @param reject What rejects it
     */
    JsFirstItemSubscriber(JsEventLoop loop, @Nullable PropagatedContext context, @Nullable Function<Object, Object> viewed, Value resolve, Value reject) {
        this.loop = loop;
        this.context = context;
        this.viewed = viewed;
        this.resolve = resolve;
        this.reject = reject;
    }

    /**
     * Subscribes to a publisher. To be called on the loop's thread.
     *
     * @param publisher The publisher
     */
    void subscribeTo(Publisher<?> publisher) {
        // JavaScript awaits the item until one of the tasks below settles the promise
        loop.began();
        try {
            publisher.subscribe(JsReactorContext.with(this, context));
        } catch (RuntimeException e) {
            // a publisher that throws where it is to signal its failure: nothing else would settle the promise
            onError(e);
        }
    }

    @Override
    public void onSubscribe(Subscription s) {
        if (subscription.get() != null || settled.get()) {
            // a subscriber is subscribed once, and one that has its answer asks for nothing more
            s.cancel();
            return;
        }
        subscription.set(s);
        s.request(1);
    }

    @Override
    public void onNext(Object item) {
        if (settled.compareAndSet(false, true)) {
            Subscription current = subscription.get();
            if (current != null) {
                current.cancel();
            }
            settle(() -> loop.settle(resolve, reject, viewed == null ? item : viewed.apply(item)));
        }
    }

    @Override
    public void onError(Throwable failure) {
        if (settled.compareAndSet(false, true)) {
            // the Java exception itself, as a call that fails without a publisher in between throws it
            settle(() -> reject.executeVoid(JsConversions.toJs(loop, JsEventLoop.unwrap(failure))));
        }
    }

    @Override
    public void onComplete() {
        if (settled.compareAndSet(false, true)) {
            settle(() -> resolve.executeVoid((Object) null));
        }
    }

    private void settle(Runnable settles) {
        try {
            loop.resume(context, () -> loop.finishing(settles));
        } catch (RejectedExecutionException e) {
            // the loop has closed, and what awaited on it
        }
    }
}

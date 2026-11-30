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
import org.jspecify.annotations.Nullable;
import org.reactivestreams.Subscriber;
import org.reactivestreams.Subscription;

/**
 * Settles a promise with the first item of a publisher: one item is requested and the subscription is cancelled when
 * it arrives. The publisher signals on any thread; the promise is settled on the loop's thread.
 */
final class JsFirstItemSubscriber implements Subscriber<Object> {

    private final JsEventLoop loop;
    // the propagated context of the call that awaits, which continues with it
    private final @Nullable PropagatedContext context;
    private final Value resolve;
    private final Value reject;
    private volatile boolean settled;
    private volatile @Nullable Subscription subscription;

    JsFirstItemSubscriber(JsEventLoop loop, @Nullable PropagatedContext context, Value resolve, Value reject) {
        this.loop = loop;
        this.context = context;
        this.resolve = resolve;
        this.reject = reject;
        // JavaScript awaits the item until one of the tasks below settles the promise
        loop.began();
    }

    @Override
    public void onSubscribe(Subscription s) {
        subscription = s;
        s.request(1);
    }

    @Override
    public void onNext(Object item) {
        if (!settled) {
            settled = true;
            Subscription current = subscription;
            if (current != null) {
                current.cancel();
            }
            loop.resume(context, () -> loop.finishing(() -> loop.settle(resolve, reject, item)));
        }
    }

    @Override
    public void onError(Throwable failure) {
        if (!settled) {
            settled = true;
            loop.resume(context, () -> loop.finishing(() -> reject.executeVoid(JsEventLoop.unwrap(failure))));
        }
    }

    @Override
    public void onComplete() {
        if (!settled) {
            settled = true;
            loop.resume(context, () -> loop.finishing(() -> resolve.executeVoid((Object) null)));
        }
    }
}

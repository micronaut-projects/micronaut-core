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

import io.micronaut.core.annotation.Experimental;
import org.reactivestreams.Publisher;
import org.reactivestreams.Subscriber;

/**
 * A publisher that is known to give one item at most, whatever its own type says. A Java method marked
 * {@link io.micronaut.core.async.annotation.SingleResult} may return any publisher, as the HTTP client returns a
 * {@code Flux} for a response. The build knows the annotation, so what such a method returns reaches TypeScript as
 * this: awaited like a promise for its item, as a {@code Mono} is, and still iterated with {@code for await}.
 *
 * @param publisher The publisher the method returned
 * @param <T> The type of the item
 * @since 5.4.0
 */
@Experimental
public record JsSinglePublisher<T>(Publisher<T> publisher) implements Publisher<T> {

    @Override
    public void subscribe(Subscriber<? super T> subscriber) {
        publisher.subscribe(subscriber);
    }
}

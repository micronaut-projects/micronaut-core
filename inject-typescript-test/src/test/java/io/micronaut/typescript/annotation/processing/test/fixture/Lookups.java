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
package io.micronaut.typescript.annotation.processing.test.fixture;

import io.micronaut.core.async.annotation.SingleResult;
import org.reactivestreams.Publisher;
import reactor.core.publisher.Flux;

/**
 * A Java object made by a static method, not injected, whose method returns a publisher of one result, as
 * {@code HttpClient.create(url)} and its {@code retrieve} are.
 */
public final class Lookups {

    private final String prefix;

    private Lookups(String prefix) {
        this.prefix = prefix;
    }

    /**
     * @param prefix What each result starts with
     * @return A new object
     */
    public static Lookups create(String prefix) {
        return new Lookups(prefix);
    }

    /**
     * @param name A name
     * @return A publisher of one result that JavaScript cannot tell is one: a Flux
     */
    @SingleResult
    public Publisher<String> find(String name) {
        return Flux.just(prefix + name);
    }

    /**
     * @param name A name
     * @return A publisher of one result that fails
     */
    @SingleResult
    public Publisher<String> fail(String name) {
        return Flux.error(new IllegalStateException("no " + name));
    }

    /**
     * @return A publisher of several results, which is not of one result
     */
    public Publisher<String> all() {
        return Flux.just("a", "b");
    }
}

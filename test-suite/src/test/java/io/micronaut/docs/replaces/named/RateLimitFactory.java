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
package io.micronaut.docs.replaces.named;

import io.micronaut.context.annotation.Factory;
import io.micronaut.context.annotation.Primary;
import io.micronaut.context.annotation.Replaces;
import jakarta.inject.Named;
import jakarta.inject.Singleton;

// tag::class[]
@Factory
public class RateLimitFactory {

    @Singleton
    @Named("search")
    RateLimit searchLimit() { // <1>
        return new RateLimit(100);
    }

    @Singleton
    @Primary // <2>
    @Replaces(value = RateLimit.class, factory = LibraryRateLimitFactory.class) // <3>
    RateLimit defaultLimit() {
        return new RateLimit(50);
    }
}
// end::class[]

/*
 * Copyright 2017-2025 original authors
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
package io.micronaut.context.env;

import io.micronaut.core.annotation.Experimental;
import org.jspecify.annotations.Nullable;

import java.util.concurrent.atomic.AtomicLong;

/**
 * A property entry models
 *
 * @param property The normalized property key
 * @param value    The property value
 * @param raw      The raw property key that originated the property
 * @param origin   The origin of the property source
 * @param order    The position among all properties written, by which a later write is told from an earlier one;
 *                 the values of a map that is written have the position of the map
 */
@Experimental
record DefaultPropertyEntry(
    String property,
    @Nullable Object value,
    String raw,
    PropertySource.Origin origin,
    long order
) implements PropertyEntry {

    private static final AtomicLong WRITES = new AtomicLong();

    DefaultPropertyEntry(String property, @Nullable Object value, String raw, PropertySource.Origin origin) {
        this(property, value, raw, origin, WRITES.incrementAndGet());
    }
}

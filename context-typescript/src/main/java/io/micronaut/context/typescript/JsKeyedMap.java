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

import java.io.Serial;
import java.util.LinkedHashMap;

/**
 * The Java copy of a {@code Map} of JavaScript. Java has one map where JavaScript tells a {@code Map} from an object
 * that is used as one. Where the source declares which is meant, the build says so. Where it declares nothing, as
 * for a property whose type is a type variable, the copy itself remembers what it was read from, so that a map that
 * came from JavaScript goes back as what it was.
 *
 * @param <K> The type of a key
 * @param <V> The type of a value
 */
@Internal
final class JsKeyedMap<K, V> extends LinkedHashMap<K, V> {

    @Serial
    private static final long serialVersionUID = 1L;
}

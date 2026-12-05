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

import java.util.Map;

/**
 * Two methods of one name, one taking a map and one any object, as {@code UriMatchTemplate.expand} has.
 */
public final class Expander {

    private Expander() {
    }

    /**
     * @param values The values, by their names
     * @return Which method was called, and what it was given
     */
    public static String expand(Map<String, Object> values) {
        return "map " + new java.util.TreeMap<>(values);
    }

    /**
     * @param bean An object whose properties are the values
     * @return Which method was called
     */
    public static String expand(Object bean) {
        return "object " + bean.getClass().getSimpleName();
    }
}

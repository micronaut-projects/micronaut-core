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
package io.micronaut.typescript.typings.members;

import java.util.AbstractList;
import java.util.Collection;
import java.util.List;
import java.util.Map;

public class Specific extends SpecificBase {
    public static String made(Object value) {
        return "object";
    }

    public static int made(long value) {
        return 1;
    }

    public String each(Collection<String> values) {
        return "collection";
    }

    public int each(List<String> values) {
        return 1;
    }

    public String any(Collection<String> values) {
        return "collection";
    }

    public int any(AbstractList<String> values) {
        return 1;
    }

    public int find(TextFirst first) {
        return 1;
    }

    public Object named(String name, Map<String, Object> values) {
        return "map";
    }

    public <T extends Number> T named(String name, Class<T> type) {
        return type.cast(1);
    }

    public int held(Map<String, Object> values) {
        return 1;
    }

    public String held(Collection<String> values) {
        return "collection";
    }

    public boolean held(String[] values) {
        return true;
    }

    public long held(Object value) {
        return 1;
    }
}

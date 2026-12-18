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

/**
 * A Java interface whose methods take and return what TypeScript has one type for, numbers above all, and that has
 * two methods of one name.
 *
 * @param <E> What is measured
 */
public interface Measured<E> {

    int size();

    long total(long start);

    Integer boxed(Integer value);

    float ratio(short part, byte whole);

    E first();

    <S extends E> S keep(S item);

    void put(String key);

    void put(String key, int count);

    default String describe() {
        put("described");
        put("counted", 2);
        return size() + " of " + first() + ", total " + total(10) + ", boxed " + boxed(4) + ", ratio " + ratio((short) 1, (byte) 4)
            + ", kept " + keep(first());
    }
}

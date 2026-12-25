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

import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;

/**
 * The copies a loop keeps of data that Java handed over as it is: one for each Java object, known by its identity.
 */
class JsStandInsTest {

    private record Book(String title) {
    }

    @Test
    void aJavaObjectHasOneCopyAndAnEqualOneHasItsOwn() {
        JsStandIns standIns = new JsStandIns();
        AtomicInteger made = new AtomicInteger();
        Book first = new Book("Dune");
        Book equal = new Book("Dune");

        Object copy = standIns.copyOf(first, java -> "copy " + made.incrementAndGet());
        assertSame(copy, standIns.copyOf(first, java -> "copy " + made.incrementAndGet()));
        Object other = standIns.copyOf(equal, java -> "copy " + made.incrementAndGet());

        assertNotSame(copy, other);
        assertEquals(2, made.get());
        assertEquals(2, standIns.size());
    }

    // a copy that is the Java object itself would hold what it is kept by for ever
    @Test
    void whatIsTheJavaObjectItselfIsNotKept() {
        JsStandIns standIns = new JsStandIns();
        Book book = new Book("Dune");

        assertSame(book, standIns.copyOf(book, java -> java));

        assertEquals(0, standIns.size());
    }
}

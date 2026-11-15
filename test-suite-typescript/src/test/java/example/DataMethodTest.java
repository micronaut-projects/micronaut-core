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
package example;

import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Java calls a method of a TypeScript class whose objects are data. The Java object is a copy, so the method runs on
 * a JavaScript object that is created from it for the call.
 */
@MicronautTest
class DataMethodTest {

    @Test
    void javaCallsAMethodOfADataClass() throws Exception {
        // the class is compiled from TypeScript, so it is named and not referenced
        Class<?> bookType = Class.forName("docs.Book");
        Object book = bookType.getConstructor(String.class, int.class).newInstance("Dune", 412);

        assertEquals("Dune (412)", bookType.getMethod("label").invoke(book));
    }
}

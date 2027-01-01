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
package io.micronaut.typescript.compiler.api;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Reading JSON without a mapper: no test of this module has an implementation of one on its class path.
 */
class JsonTreeTest {

    @Test
    void readsATree() throws IOException {
        var read = JsonTree.read("{\"name\": \"é\", \"count\": 2, \"items\": [true, null]}".getBytes(StandardCharsets.UTF_8));

        assertEquals("é", read.get("name").getStringValue());
        assertEquals(2, read.get("count").getIntValue());
        assertEquals(2, read.get("items").size());
    }

    @Test
    void nothingIsNoTree() throws IOException {
        assertNull(JsonTree.read(new byte[0]));
    }

    @Test
    void whatIsNotJsonIsAnIOException() {
        assertThrows(IOException.class, () -> JsonTree.read("{\"name\"".getBytes(StandardCharsets.UTF_8)));
    }
}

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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * A node is named in a response by its index, its kind, the identifier of its file and the path of its file, and in a
 * request by its index and the identifier of its file alone.
 */
class TscNodeHandleTest {

    @Test
    void theHandleOfAResponseIsTheHandleOfARequestWithItsKindAndPath() {
        String handle = "12.80.#345./project/src/app.ts";
        assertEquals("12.#345", TscSourceFile.requestHandle(handle));
        assertEquals("/project/src/app.ts", TscSourceFile.handlePath(handle));
    }

    @Test
    void aPathWithDotsIsReadWhole() {
        String handle = "7.214.#9./project/node_modules/typescript/lib/lib.es2015.core.d.ts";
        assertEquals("7.#9", TscSourceFile.requestHandle(handle));
        assertEquals("/project/node_modules/typescript/lib/lib.es2015.core.d.ts", TscSourceFile.handlePath(handle));
    }

    @Test
    void aHandleWrittenOtherwiseIsNotRead() {
        // as the compiler wrote them before 7.1-rc: index, kind and path
        for (String handle : new String[] {"12.80./project/src/app.ts", "12.#345", "12", ""}) {
            assertNull(TscSourceFile.requestHandle(handle), handle);
            assertNull(TscSourceFile.handlePath(handle), handle);
        }
    }
}

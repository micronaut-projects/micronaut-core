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
package io.micronaut.typescript.processing;

import io.micronaut.typescript.compiler.TypeScriptModel;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

class EnumValuesTest {

    @Test
    void aWholeNumberAnIntHoldsIsAnInt() {
        TypeScriptModel.Type limits = new TypeScriptModel.Type("app", "Limits", TypeScriptModel.TypeKind.ENUM, List.of(), null, List.of(), List.of(), null,
            List.of(), List.of("LOWEST", "HIGHEST", "BELOW", "HALF"),
            Map.of("LOWEST", (double) Integer.MIN_VALUE, "HIGHEST", (double) Integer.MAX_VALUE, "BELOW", (double) Integer.MIN_VALUE - 1, "HALF", 0.5),
            "Limits", List.of());

        assertEquals(Integer.MIN_VALUE, TypeScriptEnumStubs.value(limits, "LOWEST"));
        assertEquals(Integer.MAX_VALUE, TypeScriptEnumStubs.value(limits, "HIGHEST"));
        assertEquals((double) Integer.MIN_VALUE - 1, TypeScriptEnumStubs.value(limits, "BELOW"));
        assertEquals(0.5, TypeScriptEnumStubs.value(limits, "HALF"));
    }
}

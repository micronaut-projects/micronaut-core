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

class ModuleSourceTest {

    @Test
    void theFileOfAModuleIsNamedWhicheverSeparatorItsPathHas() {
        assertEquals("app/books.ts", TypeScriptProcessingEnvironment.source(module("/project/src/main/typescript/app/books.ts", "app")));
        assertEquals("app/books.ts", TypeScriptProcessingEnvironment.source(module("C:\\project\\src\\main\\typescript\\app\\books.ts", "app")));
        assertEquals("books.ts", TypeScriptProcessingEnvironment.source(module("C:\\project\\books.ts", "")));
    }

    private static TypeScriptModel.Module module(String fileName, String packageName) {
        return new TypeScriptModel.Module(fileName, packageName, List.of(), List.of(), List.of(), Map.of(), Map.of(), Map.of());
    }
}

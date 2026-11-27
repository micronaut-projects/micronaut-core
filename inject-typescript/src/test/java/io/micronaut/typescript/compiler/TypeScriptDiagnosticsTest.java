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
package io.micronaut.typescript.compiler;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * An error of the compiler is reported with all it says: the lines below the first say which member is wrong.
 */
@EnabledIfSystemProperty(named = "micronaut.typescript.tsc", matches = ".+")
class TypeScriptDiagnosticsTest {

    @Test
    void anErrorHasTheLinesThatSayWhichMemberIsWrong(@TempDir Path project) {
        try (TypeScriptCompiler compiler = TypeScriptCompiler.start(Path.of(System.getProperty("micronaut.typescript.tsc")), project)) {
            TypeScriptCompilationException e = assertThrows(TypeScriptCompilationException.class, () -> compiler.compile(Map.of("app/clash.ts", """
                interface Base { insert(value: string): string }
                export interface Clash extends Base { insert(value: string, other: number): string }
                """)));
            assertEquals(1, e.getErrors().size(), String.valueOf(e.getErrors()));
            String error = e.getErrors().get(0);
            assertTrue(error.startsWith("src/app/clash.ts(2,18): TS2430: Interface 'Clash' incorrectly extends interface 'Base'."), error);
            assertTrue(error.contains("\n  Types of property 'insert' are incompatible."), error);
            assertTrue(error.lines().count() > 2, error);
        }
    }
}

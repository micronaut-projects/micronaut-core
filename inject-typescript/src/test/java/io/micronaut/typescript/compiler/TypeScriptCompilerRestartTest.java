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

import io.micronaut.typescript.compiler.api.TscApiException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A compiler that serves many compilations starts its process again where it dies (BL25).
 */
@EnabledIfSystemProperty(named = "micronaut.typescript.tsc", matches = ".+")
class TypeScriptCompilerRestartTest {

    private static final Map<String, String> SOURCES = Map.of("app/greeter.ts", """
        export class Greeter {
            greet(name: string): string {
                return "Hello " + name;
            }
        }
        """);

    @Test
    void aCompilationAfterTheProcessDiedStartsANewOne(@TempDir Path project) throws Exception {
        try (TypeScriptCompiler compiler = TypeScriptCompiler.start(Path.of(System.getProperty("micronaut.typescript.tsc")), project)) {
            compiler.compile(SOURCES);
            ProcessHandle first = compiler.getProcess();
            first.destroyForcibly();
            first.onExit().get(10, TimeUnit.SECONDS);

            TypeScriptCompiler.Result result = compiler.compile(SOURCES);

            assertTrue(result.javaScript().values().stream().anyMatch(script -> script.contains("Hello ")), String.valueOf(result.javaScript()));
            assertTrue(compiler.getProcess().isAlive());
            assertNotEquals(first.pid(), compiler.getProcess().pid());
        }
    }

    @Test
    void anErrorOfTheSourcesIsReportedOnceAndStartsNoProcess(@TempDir Path project) {
        try (TypeScriptCompiler compiler = TypeScriptCompiler.start(Path.of(System.getProperty("micronaut.typescript.tsc")), project)) {
            ProcessHandle first = compiler.getProcess();

            assertThrows(TypeScriptCompilationException.class, () -> compiler.compile(Map.of("app/wrong.ts", "export const x: number = \"x\";\n")));
            assertTrue(first.isAlive());
            assertEquals(first.pid(), compiler.getProcess().pid());
        }
    }

    @Test
    void aFailureToTalkToTheProcessIsMarkedAsALostConnection() {
        assertTrue(new TscApiException("emit", "closed", new java.io.EOFException(), true).isConnectionLost());
        assertFalse(new TscApiException("emit", "rejected", null).isConnectionLost());
    }
}

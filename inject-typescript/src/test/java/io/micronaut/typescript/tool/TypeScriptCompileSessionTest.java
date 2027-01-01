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
package io.micronaut.typescript.tool;

import io.micronaut.typescript.compiler.TypeScriptCompiler;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A session keeps the process of the compiler for the few project directories compiled last, and ends the one
 * compiled longest ago where another needs one: a session that compiles many directories, as a specification that
 * compiles each test in a directory of its own, holds no more processes than that.
 */
@EnabledIfSystemProperty(named = "micronaut.typescript.tsc", matches = ".+")
class TypeScriptCompileSessionTest {

    @Test
    void theCompilerOfTheProjectCompiledLongestAgoIsEnded(@TempDir Path directory) throws Exception {
        Path tsc = Path.of(System.getProperty("micronaut.typescript.tsc"));
        try (TypeScriptCompile.Session session = new TypeScriptCompile.Session()) {
            List<TypeScriptCompiler> compilers = new ArrayList<>();
            for (int i = 0; i < 4; i++) {
                compilers.add(session.compiler(tsc, Files.createDirectories(directory.resolve("project" + i)), Map.of()));
            }
            // the first project is compiled again, so the second is the one compiled longest ago
            assertSame(compilers.get(0), session.compiler(tsc, directory.resolve("project0"), Map.of()));
            for (int i = 4; i < 6; i++) {
                compilers.add(session.compiler(tsc, Files.createDirectories(directory.resolve("project" + i)), Map.of()));
            }

            for (int ended : new int[] {1, 2}) {
                ProcessHandle process = compilers.get(ended).getProcess();
                process.onExit().get(10, TimeUnit.SECONDS);
                assertFalse(process.isAlive(), "the compiler of project" + ended + " is still running");
            }
            for (int kept : new int[] {0, 3, 4, 5}) {
                assertTrue(compilers.get(kept).getProcess().isAlive(), "the compiler of project" + kept + " was ended");
            }
        }
    }
}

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
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A compiler that serves many compilations, as the one of development mode or of a JVM of tests does, keeps the
 * memory of its process: the server holds a snapshot, a program and its checker, until it is released, and each
 * compilation releases the snapshots it opened, whether it succeeds or fails.
 */
@EnabledIfSystemProperty(named = "micronaut.typescript.tsc", matches = ".+")
@DisabledOnOs(value = OS.WINDOWS, disabledReason = "reads the resident memory of the process with ps")
class TypeScriptCompilerMemoryTest {

    // Kept, the snapshots of these compilations add some 500 MB to the process; released, some 30
    private static final long GROWTH_LIMIT_MB = 200;

    @Test
    void manyCompilationsDoNotGrowTheProcess(@TempDir Path project) throws Exception {
        declarations(project);
        try (TypeScriptCompiler compiler = TypeScriptCompiler.start(Path.of(System.getProperty("micronaut.typescript.tsc")), project)) {
            for (int i = 0; i < 5; i++) {
                compiler.compile(Map.of("app/classes.ts", classes(i, "")));
            }
            long before = residentMb(compiler.getProcess());
            for (int i = 5; i < 65; i++) {
                compiler.compile(Map.of("app/classes.ts", classes(i, "")));
            }
            long after = residentMb(compiler.getProcess());

            System.out.println("[memory] " + before + " MB to " + after + " MB over 60 compilations");
            assertTrue(after - before < GROWTH_LIMIT_MB, "The process grew from " + before + " MB to " + after + " MB over 60 compilations");
        }
    }

    @Test
    void compilationsThatFailDoNotGrowTheProcess(@TempDir Path project) throws Exception {
        declarations(project);
        try (TypeScriptCompiler compiler = TypeScriptCompiler.start(Path.of(System.getProperty("micronaut.typescript.tsc")), project)) {
            for (int i = 0; i < 5; i++) {
                compiler.compile(Map.of("app/classes.ts", classes(i, "")));
            }
            long before = residentMb(compiler.getProcess());
            for (int i = 5; i < 65; i++) {
                int round = i;
                assertThrows(TypeScriptCompilationException.class,
                    () -> compiler.compile(Map.of("app/classes.ts", classes(round, "export const wrong: number = \"x\";\n"))));
            }
            long after = residentMb(compiler.getProcess());

            assertTrue(after - before < GROWTH_LIMIT_MB, "The process grew from " + before + " MB to " + after + " MB over 60 failed compilations");
        }
    }

    // Declarations as large as those of a class path of Java, where the build writes them: every program of the
    // compiler holds them, so a snapshot that is kept holds tens of MB
    private static void declarations(Path project) throws IOException {
        StringBuilder declared = new StringBuilder();
        for (int c = 0; c < 4000; c++) {
            declared.append("declare class JavaType").append(c).append(" {\n");
            for (int m = 0; m < 10; m++) {
                declared.append("    method").append(m).append("(argument: string, other: number): JavaType").append((c + m) % 4000).append(";\n");
            }
            declared.append("}\n");
        }
        Path file = project.resolve(".micronaut/types/java.d.ts");
        Files.createDirectories(file.getParent());
        Files.writeString(file, declared);
    }

    // two hundred classes, named for the round so that no compilation finds the program of another
    private static String classes(int round, String extra) {
        StringBuilder source = new StringBuilder(extra);
        for (int c = 0; c < 200; c++) {
            source.append("export class Type").append(c).append("Round").append(round).append(" {\n")
                .append("    value: number = ").append(c).append(";\n")
                .append("    twice(): number {\n        return this.value * 2;\n    }\n}\n");
        }
        return source.toString();
    }

    private static long residentMb(ProcessHandle process) throws IOException, InterruptedException {
        Process ps = new ProcessBuilder("ps", "-o", "rss=", "-p", Long.toString(process.pid())).start();
        String out = new String(ps.getInputStream().readAllBytes(), StandardCharsets.UTF_8).strip();
        ps.waitFor();
        return Long.parseLong(out) / 1024;
    }
}

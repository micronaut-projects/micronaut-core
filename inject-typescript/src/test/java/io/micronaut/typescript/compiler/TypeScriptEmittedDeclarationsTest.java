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

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The declarations the compiler writes for a source say the types the source has, and not those of the copy the
 * JavaScript is emitted from, where an await goes through functions of the run time.
 */
@EnabledIfSystemProperty(named = "micronaut.typescript.tsc", matches = ".+")
class TypeScriptEmittedDeclarationsTest {

    @Test
    void whatAnAsyncMethodReturnsKeepsTheTypeTheCompilerInferred(@TempDir Path project) {
        try (TypeScriptCompiler compiler = TypeScriptCompiler.start(Path.of(System.getProperty("micronaut.typescript.tsc")), project)) {
            TypeScriptCompiler.Result result = compiler.compile(Map.of("app/books.ts", """
                export interface JavaSinglePublisher<T> extends PromiseLike<T | null> {
                }

                export class Books {
                    async count() {
                        const counted = await Promise.resolve(3);
                        return counted;
                    }

                    async first(titles: JavaSinglePublisher<string>) {
                        return await titles;
                    }

                    async logged() {
                        await Promise.resolve();
                        return console;
                    }
                }
                """));

            String declarations = result.declarations().get("app/books.ts");
            assertTrue(declarations.contains("count(): Promise<number>;"), declarations);
            assertTrue(declarations.contains("first(titles: JavaSinglePublisher<string>): Promise<string | null>;"), declarations);
            assertTrue(declarations.contains("logged(): Promise<Console>;"), declarations);
            assertTrue(!declarations.contains("any"), declarations);
        }
    }
}

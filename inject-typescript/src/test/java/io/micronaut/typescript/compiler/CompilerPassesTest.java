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

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What the passes over the sources write into the copy the JavaScript is emitted from, and the model they read,
 * where a source is written in a way the passes did not expect before.
 */
@EnabledIfSystemProperty(named = "micronaut.typescript.tsc", matches = ".+")
class CompilerPassesTest {

    private static Path project;
    private static TypeScriptCompiler compiler;

    @BeforeAll
    static void start() throws IOException {
        project = Files.createTempDirectory("compiler-passes");
        compiler = TypeScriptCompiler.start(Path.of(System.getProperty("micronaut.typescript.tsc")), project);
    }

    @AfterAll
    static void stop() {
        compiler.close();
    }

    private static String emitted(String source) {
        return compiler.compile(Map.of("app/passes.ts", source)).javaScript().get("/app/passes.js");
    }

    @Test
    void aModuleThatNamesAPropertyConsoleIsGivenNoConsole() {
        String javaScript = emitted("""
            const options = { console: 1 };
            export class Options {
                console(): number {
                    return options.console;
                }
            }
            """);

        assertFalse(javaScript.contains(ModuleConsoles.SCHEME), javaScript);
    }

    @Test
    void theConsoleIsImportedAfterTheMarkOfTheOrderOfTheBytesAndTheDirectivesOfTheCompiler() {
        String javaScript = emitted("﻿/// <reference lib=\"es2023\" />\nexport function log(): void {\n    console.log(\"logged\");\n}\n");

        assertTrue(javaScript.contains("import console from \"" + ModuleConsoles.SCHEME + "app.passes\";"), javaScript);
        // the directive stays where the compiler reads it, and the call on its line
        assertTrue(javaScript.contains("/// <reference lib=\"es2023\" />"), javaScript);
        assertTrue(javaScript.lines().toList().get(2).contains("console.log"), javaScript);
    }

    @Test
    void anAwaitOfAnAliasOfAPublisherOfOneResultIsMarked() {
        String javaScript = emitted("""
            export interface JavaSinglePublisher<T> extends PromiseLike<T | null> {
            }
            export type Found = JavaSinglePublisher<string>;

            export async function first(found: Found, later: Promise<JavaSinglePublisher<string>>): Promise<unknown> {
                const value = await found;
                const publisher = await later;
                return [value, publisher];
            }
            """);

        assertTrue(javaScript.contains(SinglePublisherAwaits.FUNCTION + "(found)"), javaScript);
        assertFalse(javaScript.contains(SinglePublisherAwaits.FUNCTION + "(later)"), javaScript);
    }

    @Test
    void anImportOfTypesAloneIsOneWhateverIsWrittenAroundTheKeyword() {
        TypeScriptModel.Module module = compiler.compile(Map.of("app/passes.ts", """
            import type{ Reader } from "java:java.io";
            import /* of types */ type { Writer } from "java:java.io";
            import { type Closeable, Flushable } from "java:java.io";

            export class Passes {
                constructor(readonly reader: Reader, readonly writer: Writer, readonly closeable: Closeable, readonly flushable: Flushable) {
                }
            }
            """, "types/java.d.ts", """
            declare module "java:java.io" {
                export interface Reader {
                }
                export interface Writer {
                }
                export interface Closeable {
                }
                export const Flushable: { readonly prototype: Flushable };
                export interface Flushable {
                }
            }
            """)).modules().stream().filter(each -> each.fileName().endsWith("app/passes.ts")).findFirst().orElseThrow();

        assertEquals(1, module.javaImports().size(), module.javaImports().toString());
        assertTrue(module.javaImports().get(0).toString().contains("Flushable"), module.javaImports().toString());
    }
}

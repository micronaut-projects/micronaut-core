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
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What a catch clause caught goes through a function of the run time, and nothing that only reads like a clause does.
 * The JavaScript keeps every line of the source where it was.
 */
@EnabledIfSystemProperty(named = "micronaut.typescript.tsc", matches = ".+")
class CatchClausesTest {

    private static Path project;
    private static TypeScriptCompiler compiler;

    @BeforeAll
    static void start() throws IOException {
        project = Files.createTempDirectory("catch-clauses");
        compiler = TypeScriptCompiler.start(Path.of(System.getProperty("micronaut.typescript.tsc")), project);
    }

    @AfterAll
    static void stop() {
        compiler.close();
    }

    private static TypeScriptCompiler.Result compiled(String source) {
        return compiler.compile(Map.of("app/caught.ts", source));
    }

    private static String emitted(String source) {
        return compiled(source).javaScript().get("/app/caught.js");
    }

    // the line of the source, from one, that the table of the module says the line of the JavaScript with the part
    // was emitted for
    private static int mappedLine(TypeScriptCompiler.Result result, String part) {
        String javaScript = result.javaScript().get("/app/caught.js");
        String row = result.sourceLines().get("/app/caught.js").lines().toList().get(lineOf(javaScript, part) + 1);
        return Integer.parseInt(row.split(" ")[0].split(":")[1]);
    }

    private static int lineOf(String text, String part) {
        List<String> lines = text.lines().toList();
        for (int i = 0; i < lines.size(); i++) {
            if (lines.get(i).contains(part)) {
                return i;
            }
        }
        throw new AssertionError(part + " is not in\n" + text);
    }

    @Test
    void whatAClauseCaughtGoesThroughTheFunctionWhereItsBlockStarts() {
        String source = """
            export function run(task: () => void): string {
                try {
                    task();
                    return "done";
                } catch (e: unknown) {
                    return String(e);
                }
            }
            """;
        TypeScriptCompiler.Result result = compiled(source);
        String javaScript = result.javaScript().get("/app/caught.js");

        assertTrue(javaScript.contains("catch (e) {"), javaScript);
        assertTrue(javaScript.contains("e = __micronautCaught(e);"), javaScript);
        assertEquals(lineOf(source, "return String(e)") + 1, mappedLine(result, "return String(e)"), javaScript);
    }

    @Test
    void aMethodNamedCatchIsNoClause() {
        String javaScript = emitted("""
            export class Later {
                catch(handler: (error: unknown) => void) {
                    return this;
                }
            }
            export function later(promise: Promise<string>) {
                return promise.catch((e) => String(e));
            }
            """);

        assertFalse(javaScript.contains("__micronautCaught"), javaScript);
    }

    @Test
    void aPatternOverLinesIsGivenWhatTheFunctionHandsBackOnTheLinesItWasOn() {
        String source = """
            export function run(task: () => void): string {
                try {
                    task();
                    return "done";
                } catch ({
                    message,
                    cause = "none",
                }: any) {
                    return message + cause;
                }
            }
            """;
        TypeScriptCompiler.Result result = compiled(source);
        String javaScript = result.javaScript().get("/app/caught.js");

        assertTrue(javaScript.contains("catch (" + CatchClauses.PLACEHOLDER + ") {"), javaScript);
        assertTrue(javaScript.contains("let { message, cause = \"none\", } = __micronautCaught(" + CatchClauses.PLACEHOLDER + ");"), javaScript);
        assertEquals(lineOf(source, "return message + cause") + 1, mappedLine(result, "return message + cause"), javaScript);
    }

    @Test
    void whatReadsAsARegularExpressionOrADivisionDoesNotKeepAClauseFromBeingChanged() {
        String source = """
            export function count(items: string[]): number {
                let counted = 0;
                const half = counted++ / 2;
                if (items.length) /catch \\(e\\) \\{/.test(items[0]);
                const text = "catch (x) {";
                try {
                    counted = half / items.length;
                } catch ({ message = "x" }: any) {
                    return message.length;
                }
                return counted;
            }
            """;
        TypeScriptCompiler.Result result = compiled(source);
        String javaScript = result.javaScript().get("/app/caught.js");

        assertTrue(javaScript.contains("const text = \"catch (x) {\";"), javaScript);
        assertTrue(javaScript.contains("catch (" + CatchClauses.PLACEHOLDER + ") {"), javaScript);
        assertTrue(javaScript.contains("let { message = \"x\" } = __micronautCaught(" + CatchClauses.PLACEHOLDER + ");"), javaScript);
        assertEquals(lineOf(source, "return message.length") + 1, mappedLine(result, "return message.length"), javaScript);
    }

    @Test
    void aPatternIsBoundToANameTheFileDoesNotHave() {
        String javaScript = emitted("""
            export function run(task: () => void): string {
                try {
                    task();
                    return "done";
                } catch ({ message }: any) {
                    const __micronautError = message;
                    return __micronautError;
                }
            }
            """);

        assertTrue(javaScript.contains("catch (" + CatchClauses.PLACEHOLDER + "1) {"), javaScript);
        assertTrue(javaScript.contains("const __micronautError = message;"), javaScript);
    }

    @Test
    void aClauseThatBindsNothingIsLeftAlone() {
        String javaScript = emitted("""
            export function quietly(task: () => void) {
                try {
                    task();
                } catch {
                    return false;
                }
                return true;
            }
            """);

        assertFalse(javaScript.contains("__micronautCaught"), javaScript);
    }
}

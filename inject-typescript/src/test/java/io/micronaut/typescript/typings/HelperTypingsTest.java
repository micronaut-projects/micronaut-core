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
package io.micronaut.typescript.typings;

import io.micronaut.typescript.compiler.TypeScriptCompilationException;
import io.micronaut.typescript.compiler.TypeScriptCompiler;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What the hand-written declarations of the helper types and of the modules of Node.js let a source write, checked
 * by the compiler.
 */
@EnabledIfSystemProperty(named = "micronaut.typescript.tsc", matches = ".+")
class HelperTypingsTest {

    private static TypeScriptCompiler compiler;

    @BeforeAll
    static void start() throws Exception {
        Path project = Files.createTempDirectory("helper-typings");
        Path types = project.resolve(".micronaut/types");
        Files.createDirectories(types);
        JavaApiTypings.generate(List.of(), List.of(), name -> true, Map.of()).writeTo(types);
        NodeTypings.writeTo(types, null);
        compiler = TypeScriptCompiler.start(Path.of(System.getProperty("micronaut.typescript.tsc")), project);
    }

    @AfterAll
    static void stop() {
        compiler.close();
    }

    private static void compiles(String source) {
        compiler.compile(Map.of("app/typed.ts", source));
    }

    private static String refused(String source) {
        return assertThrows(TypeScriptCompilationException.class, () -> compiles(source)).getMessage();
    }

    @Test
    void theHelperTypesSayWhatTheJavaTypesHave() {
        compiles("""
            import { Logger } from "micronaut";
            import type { JavaCollection, JavaOptional, JavaList, JavaMap, JavaThrowable } from "micronaut";

            export {};

            declare function copyOf<E>(values: JavaCollection<E> | readonly E[]): E[];

            // what the model of the sources has no type for is not exported
            class Typed {
                check(name: JavaOptional<string>, list: JavaList<string>, map: JavaMap<string, number>, failure: JavaThrowable): string {
                    const log = new Logger("typed");
                    log.error("failed", failure);
                    log.warn("failed", new Error("failed"));
                    log.info("with fields", { name: "a" }, failure);
                    const text: string = name.orElse("none");
                    const maybe: string | null = name.orElse(null);
                    const thrown: string = name.orElseThrow(() => new Error("none"));
                    list.set(0, "a");
                    list.add(1, "b");
                    list.addAll(["c"]);
                    const like: ArrayLike<string> = list;
                    const part: JavaList<string> = list.subList(0, list.indexOf("a"));
                    const counted: number = map.getOrDefault("a", 0);
                    map.putAll(new Map([["b", 2]]));
                    map.forEach((key, value) => log.debug(key + value));
                    // the type of an element is inferred from a list where a collection is taken, as Set.copyOf takes one
                    const copied: string[] = copyOf(list);
                    list.clear();
                    return text + maybe + thrown + like.length + part.size() + counted + copied.length;
                }
            }
            """);
    }

    @Test
    void anErrorIsNoFieldsOfALineAndACollectionIsNoSet() {
        assertTrue(refused("""
            import { Logger } from "micronaut";

            export const logged = () => new Logger("typed").error("failed", new Error("one"), new Error("two"));
            """).contains("TS2"));
        assertTrue(refused("""
            import type { JavaCollection, JavaSet } from "micronaut";

            export const asSet = (values: JavaCollection<string>): JavaSet<string> => values;
            """).contains("TS2"));
    }

    @Test
    void theModulesOfNodeSayWhatTheRunTimeHas() {
        compiles("""
            import { EventEmitter, errorMonitor } from "node:events";
            import util, { promisify } from "node:util";
            import buffer, { INSPECT_MAX_BYTES, atob, btoa, Blob, File } from "node:buffer";

            export {};

            class Node {
                async check(): Promise<string> {
                    const monitor: typeof errorMonitor = EventEmitter.errorMonitor;
                    const encoder = new util.TextEncoder();
                    const decoder = new util.TextDecoder();
                    const read = promisify((path: string, flags: number, done: (error: unknown, value: string) => void) => done(null, path + flags));
                    const text: string = await read("a", 1);
                    return String(monitor) + decoder.decode(encoder.encode(text)) + INSPECT_MAX_BYTES + buffer.INSPECT_MAX_BYTES + atob(btoa("x"))
                        + typeof Blob + typeof File;
                }
            }
            """);
    }
}

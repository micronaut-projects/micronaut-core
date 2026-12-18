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

import io.micronaut.typescript.compiler.TypeScriptModel.Method;
import io.micronaut.typescript.compiler.TypeScriptModel.Module;
import io.micronaut.typescript.compiler.TypeScriptModel.SuperArgument;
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

/**
 * What the model says of constructors and of the values of annotations: what a constructor passes to {@code super()},
 * the other constructors of a class an interface merges with, what a constructor throws, and a number with a sign.
 */
@EnabledIfSystemProperty(named = "micronaut.typescript.tsc", matches = ".+")
class TypeScriptConstructorModelTest {

    private static final String JAVA_TYPES = """
        declare module "java:test.annotations" {
            export function Order(value: number): ClassDecorator;
        }
        declare module "java:java.io" {
            export interface IOException {
            }
        }
        """;

    private static Path project;
    private static TypeScriptCompiler compiler;

    @BeforeAll
    static void start() throws IOException {
        project = Files.createTempDirectory("constructor-model");
        compiler = TypeScriptCompiler.start(Path.of(System.getProperty("micronaut.typescript.tsc")), project);
    }

    @AfterAll
    static void stop() {
        compiler.close();
    }

    private static Module module(String source) {
        TypeScriptCompiler.Result result = compiler.compile(Map.of("app/model.ts", source, "types/java.d.ts", JAVA_TYPES));
        return result.modules().stream().filter(module -> module.fileName().endsWith("app/model.ts")).findFirst().orElseThrow();
    }

    private static TypeScriptModel.Type type(Module module, String name) {
        return module.types().stream().filter(type -> type.name().equals(name) && type.isClass()).findFirst().orElseThrow();
    }

    @Test
    void aNumberWithASignIsPassedToSuperAsANumber() {
        Module module = module("""
            export class Base {
                constructor(readonly count: number) {
                }
            }
            export class Below extends Base {
                constructor() {
                    super(-1);
                }
            }
            export class Above extends Base {
                constructor() {
                    super(+2);
                }
            }
            """);

        assertEquals(List.of(new SuperArgument(SuperArgument.Kind.NUMBER, "-1")), module.superArguments().get("Below"));
        assertEquals(List.of(new SuperArgument(SuperArgument.Kind.NUMBER, "2")), module.superArguments().get("Above"));
    }

    @Test
    void theOperatorOfANumberOfAnAnnotationIsTheOneWritten() {
        Module module = module("""
            import { Order } from "java:test.annotations";

            @Order(-5)
            export class Negated {
            }
            @Order(+5)
            export class Plus {
            }
            @Order(~5)
            export class Complemented {
            }
            """);

        assertEquals(-5L, type(module, "Negated").annotations().get(0).members().get("value"));
        assertEquals(5L, type(module, "Plus").annotations().get(0).members().get("value"));
        assertEquals(-6L, type(module, "Complemented").annotations().get(0).members().get("value"));
    }

    @Test
    void aClassAnInterfaceMergesWithKeepsItsOtherConstructorsAndWhatItsConstructorThrows() {
        Module module = module("""
            import type { IOException } from "java:java.io";

            export interface Pages {
                count(): number;
            }
            export class Pages {
                constructor(title: string);
                /**
                 * @throws {IOException} where the pages cannot be read
                 */
                constructor(readonly title: string, readonly first: number = 1) {
                }
                count(): number {
                    return this.first;
                }
            }
            """);

        TypeScriptModel.Type pages = type(module, "Pages");
        Method constructor = pages.constructor();
        assertEquals(List.of("java.io.IOException"), constructor == null ? null : constructor.thrown());
        assertEquals(1, pages.otherConstructors().size());
        assertEquals(1, pages.otherConstructors().get(0).parameters().size());
        assertEquals(List.of("java.io.IOException"), pages.otherConstructors().get(0).thrown());
    }
}

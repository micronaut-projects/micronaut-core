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
package io.micronaut.dev;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The tests written in TypeScript that a change affects, read from what their sources import.
 */
class TypeScriptAffectedTestsTest {

    @TempDir
    Path project;
    private Path application;
    private Path tests;

    @BeforeEach
    void sources() throws IOException {
        application = project.resolve("src");
        tests = project.resolve("test");
        write(application, "shop/prices.ts", "export function priceOf(sku: string): number {\n    return 120;\n}\n");
        // a bean is handed another by its type, which is all the source imports of it
        write(application, "shop/orders.ts", """
            import { Singleton } from "java:jakarta.inject";
            import type { Stock } from "./stock";
            import { priceOf } from "./prices.js";

            @Singleton
            export class Orders {
                constructor(private readonly stock: Stock) {
                }
            }
            """);
        write(application, "shop/stock.ts", "export class Stock {\n}\n");
        write(application, "shop/greeter.ts", "export class Greeter {\n}\n");
        write(application, "billing/index.ts", "export class Invoices {\n}\n");
        // a test of a bean, a test of another, one that names a directory, and one that calls the server
        write(tests, "shop/orders.test.ts", """
            import { expect, it } from "vitest";
            import { inject } from "micronaut/test";
            import { Orders } from "./orders";

            it("places", () => expect(inject(Orders)).toBeDefined());
            """);
        write(tests, "shop/greeter.test.ts", "import { Greeter } from \"./greeter\";\nimport { it } from \"vitest\";\nit(\"greets\", () => new Greeter());\n");
        write(tests, "billing.spec.ts", "import { Invoices } from './billing';\nimport { it } from \"vitest\";\nit(\"bills\", () => new Invoices());\n");
        write(tests, "http/routes.test.ts", """
            import { it } from "vitest";
            import { inject } from "micronaut/test";
            import { EmbeddedServer } from "java:io.micronaut.runtime.server";

            it("answers", async () => fetch(String(inject(EmbeddedServer).getURL())));
            """);
        // and one written with the annotations of JUnit, whose class is named as it names it
        write(tests, "shop/StockTest.ts", """
            import { Test } from "java:org.junit.jupiter.api";
            import { Stock } from "./stock";

            export class StockTest {
                constructor(private readonly stock: Stock) {
                }

                @Test
                counts(): void {
                }
            }
            """);
    }

    @Test
    void aTestIsAffectedByWhatItsSourceReaches() {
        // through an import of a value, with the extension of the module that is emitted
        assertEquals(Set.of("shop.orders_test", "http.routes_test"), affected(Set.of(application.resolve("shop/prices.ts")), Set.of()));
        // through an import of a type, and by the class a test of JUnit declares
        assertEquals(Set.of("shop.orders_test", "shop.StockTest", "http.routes_test"), affected(Set.of(application.resolve("shop/stock.ts")), Set.of()));
        // through a directory, whose index is the module
        assertEquals(Set.of("billing_spec", "http.routes_test"), affected(Set.of(application.resolve("billing/index.ts")), Set.of()));
        // a source that was deleted is what its imports still name
        assertEquals(Set.of("shop.greeter_test", "http.routes_test"), affected(Set.of(application.resolve("shop/gone.ts"), application.resolve("shop/greeter.ts")), Set.of()));
    }

    @Test
    void aTestThatCallsTheApplicationFromOutsideIsAffectedByAllOfIt() throws IOException {
        // the test of the routes imports nothing of the application, and runs for every change of it
        write(application, "shop/unused.ts", "export const unused = 1;\n");
        assertEquals(Set.of("http.routes_test"), affected(Set.of(application.resolve("shop/unused.ts")), Set.of()));
        // and so does a test that reaches a source that does: a declarative client
        write(application, "shop/greeter.ts", "import { Client } from \"java:io.micronaut.http.client.annotation\";\nexport class Greeter {\n}\n");
        assertEquals(Set.of("http.routes_test", "shop.greeter_test"), affected(Set.of(application.resolve("shop/unused.ts")), Set.of()));
        // a change of a test is no change of the application
        assertEquals(Set.of("billing_spec"), affected(Set.of(), Set.of(tests.resolve("billing.spec.ts"))));
    }

    @Test
    void aSourceAmongTheTestsThatIsNoTestAffectsEveryTest() throws IOException {
        write(tests, "shop/fixed-prices.ts", "import { Replaces } from \"java:io.micronaut.context.annotation\";\nexport class FixedPrices {\n}\n");
        Set<String> every = Set.of("shop.orders_test", "shop.greeter_test", "billing_spec", "http.routes_test", "shop.StockTest");
        assertEquals(every, affected(Set.of(), Set.of(tests.resolve("shop/fixed-prices.ts"))));
        // as does a change of a source of the application in another language
        assertEquals(every, TypeScriptAffectedTests.of(List.of(application), List.of(tests), Set.of(), Set.of(), Set.of(), true));
    }

    @Test
    void whatVitestIsToldToMockOrToImportAsItIsIsImported() throws IOException {
        write(tests, "shop/mocked.test.ts", """
            import { it, vi } from "vitest";
            vi.mock("./prices");
            it("mocks", async () => {
                await vi.importActual<typeof import("./stock")>("./stock");
            });
            """);
        assertEquals(Set.of("shop.mocked_test", "shop.orders_test", "http.routes_test"), affected(Set.of(application.resolve("shop/prices.ts")), Set.of()));
        assertEquals(Set.of("shop.mocked_test", "shop.orders_test", "shop.StockTest", "http.routes_test"), affected(Set.of(application.resolve("shop/stock.ts")), Set.of()));
    }

    @Test
    void theDirectoryOfTheRootsIsItsIndex() throws IOException {
        write(application, "index.ts", "export const name = \"shop\";\n");
        write(tests, "root.test.ts", "import { it } from \"vitest\";\nimport { name } from \".\";\nit(\"names\", () => name);\n");
        assertEquals(Set.of("root_test", "http.routes_test"), affected(Set.of(application.resolve("index.ts")), Set.of()));
    }

    @Test
    void whatACommentOrAStringSaysIsNoCode() throws IOException {
        write(tests, "shop/commented.test.ts", """
            import { it } from "vitest";
            // import { priceOf } from "./prices";
            /* fetch(url) */
            it("says", () => "import { Stock } from './stock'; fetch(");
            """);
        // a source among the tests that a comment calls a @MicronautTest is still no test
        write(tests, "shop/helper.ts", "// unlike a @MicronautTest, a class @Test does not mark\nexport class Helper {\n}\n");
        assertEquals(Set.of("shop.orders_test", "http.routes_test"), affected(Set.of(application.resolve("shop/prices.ts")), Set.of()));
        assertEquals(Set.of("shop.orders_test", "shop.greeter_test", "billing_spec", "http.routes_test", "shop.StockTest", "shop.commented_test"),
            affected(Set.of(), Set.of(tests.resolve("shop/helper.ts"))));
        // what a template interpolates is code
        write(tests, "shop/interpolated.test.ts", "import { it } from \"vitest\";\nit(\"calls\", async () => `${await fetch(\"/x\")} and ${`${\"}\"}`}`);\n");
        assertEquals(Set.of("shop.orders_test", "http.routes_test", "shop.interpolated_test"), affected(Set.of(application.resolve("shop/prices.ts")), Set.of()));
    }

    @Test
    void aTestThatWasDeletedAffectsNoOtherTest() {
        // a test of JUnit that is gone, by its name, and a test file
        assertEquals(Set.of(), affected(Set.of(), Set.of(tests.resolve("shop/GoneTest.ts"), tests.resolve("shop/gone.test.ts"))));
        // a source among the tests that is gone and was named as no test may have been part of the application of each
        assertEquals(Set.of("shop.orders_test", "shop.greeter_test", "billing_spec", "http.routes_test", "shop.StockTest"),
            affected(Set.of(), Set.of(tests.resolve("shop/fixed-prices.ts"))));
    }

    @Test
    void theClassOfATestNamedAfterAKeywordIsNamedAsTheBuildNamesIt() throws IOException {
        write(tests, "shop/new.ts", "import { Test } from \"java:org.junit.jupiter.api\";\nimport { Stock } from \"./stock\";\nexport class NewStock {\n    @Test\n    adds(): void {\n    }\n}\n");
        assertEquals(Set.of("shop.orders_test", "shop.StockTest", "shop.new_", "shop.NewStock", "http.routes_test"), affected(Set.of(application.resolve("shop/stock.ts")), Set.of()));
    }

    @Test
    void aModuleOfAnOutputThatChangedIsItsSource() {
        // what another process compiled into the output of the application
        assertEquals(Set.of("shop.greeter_test", "http.routes_test"), TypeScriptAffectedTests.of(List.of(application), List.of(tests), Set.of(), Set.of(),
            Set.of("META-INF/micronaut/typescript/modules/shop/greeter.js", "META-INF/micronaut/typescript/modules/shop/greeter.js.lines", "META-INF/micronaut/typescript/model.json"), false));
        // the module of a test is that test, and no change of the application
        assertEquals(Set.of("billing_spec"), TypeScriptAffectedTests.of(List.of(application), List.of(tests), Set.of(), Set.of(),
            Set.of("META-INF/micronaut/typescript/modules/billing.spec.js"), false));
        assertEquals(Set.of(), TypeScriptAffectedTests.of(List.of(application), List.of(tests), Set.of(), Set.of(), Set.of("application.yml"), false));
        assertEquals(Set.of(), TypeScriptAffectedTests.of(List.of(application), List.of(), Set.of(application.resolve("shop/greeter.ts")), Set.of(), Set.of(), false));
    }

    private Set<String> affected(Set<Path> changedApplication, Set<Path> changedTests) {
        return TypeScriptAffectedTests.of(List.of(application), List.of(tests), changedApplication, changedTests, Set.of(), false);
    }

    private static void write(Path root, String path, String text) throws IOException {
        Path file = root.resolve(path);
        Files.createDirectories(file.getParent());
        Files.writeString(file, text);
    }
}

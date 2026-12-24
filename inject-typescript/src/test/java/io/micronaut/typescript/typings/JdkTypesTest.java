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

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The types of the JDK a build declares: those its sources import.
 */
class JdkTypesTest {

    @Test
    void theTypesOfTheJdkThatSourcesImportAreRead() throws IOException {
        Map<String, byte[]> types = JavaApiTypings.jdkTypes(List.of("""
            import { MessageDigest } from "java:java.security";
            import { type Path, Paths as P } from "java:java.nio.file";
            import type { TimeUnit } from 'java:java.util.concurrent';
            import { Controller } from "java:io.micronaut.http.annotation";
            import { Missing } from "java:java.util";
            """, """
            import {
                Duration,
                Instant
            } from "java:java.time";
            """), List.of("java.lang.Runnable"));

        assertEquals(List.of("java.lang.Runnable", "java.security.MessageDigest", "java.nio.file.Path", "java.nio.file.Paths",
            "java.util.concurrent.TimeUnit", "java.time.Duration", "java.time.Instant"), List.copyOf(types.keySet()));
        assertTrue(types.values().stream().allMatch(bytes -> bytes.length > 4 && (bytes[0] & 0xFF) == 0xCA && (bytes[1] & 0xFF) == 0xFE));
    }

    @Test
    void anImportedTypeOfTheJdkIsDeclared() throws IOException {
        Map<String, byte[]> types = JavaApiTypings.jdkTypes(List.of("import { MessageDigest } from \"java:java.security\";"), List.of());
        JavaApiTypings.Result result = JavaApiTypings.generate(List.of(), List.copyOf(types.values()), name -> name.startsWith("java."), Map.of());

        String security = result.files().get("java/java.security.d.ts");
        assertTrue(security.contains("declare module \"java:java.security\" {"), security);
        assertTrue(security.contains("class MessageDigest"), security);
        assertTrue(security.contains("static getInstance(arg0: string): MessageDigest;"), security);
    }

    @Test
    void theTypesATypeOfTheJdkDeclaresInsideItselfAreReadWithIt() throws IOException {
        Map<String, byte[]> types = JavaApiTypings.jdkTypes(List.of("import { WebSocket } from \"java:java.net.http\";"), List.of());

        assertTrue(types.containsKey("java.net.http.WebSocket$Listener"), types.keySet().toString());
        JavaApiTypings.Result result = JavaApiTypings.generate(List.of(), List.copyOf(types.values()), name -> name.startsWith("java."), Map.of());
        String http = result.files().get("java/java.net.http.d.ts");
        assertTrue(http.contains("export namespace WebSocket {"), http);
        assertTrue(http.contains("export abstract class Listener {"), http);
    }

    @Test
    void aTypeOfTheJdkThatTheApiNamesIsDeclaredAndWhatItNamesInTurnIsNot() throws IOException {
        byte[] names;
        try (var stream = JdkTypesTest.class.getResourceAsStream("JdkNames.class")) {
            names = stream.readAllBytes();
        }
        JavaApiTypings.Result result = JavaApiTypings.generate(List.of(), List.of(names), name -> name.startsWith("java.") || name.startsWith("io.micronaut"), Map.of());

        String api = result.files().get("java/io.micronaut.typescript.typings.d.ts");
        assertTrue(api.contains("names(): Stream<string>;"), api);
        assertTrue(api.contains("locales(locales: JavaList<Locale> | readonly Locale[]): void;"), api);
        String stream = result.files().get("java/java.util.stream.d.ts");
        assertTrue(stream != null && stream.contains("abstract class Stream<T = any>"), String.valueOf(result.files().keySet()));
        assertTrue(result.files().get("java/java.time.d.ts").contains("class Duration"), result.files().get("java/java.time.d.ts"));
        assertTrue(result.files().get("java/java.util.d.ts").contains("class Locale"), result.files().get("java/java.util.d.ts"));
        // what Stream names, a Collector, is not followed
        assertTrue(!stream.contains("class Collector"), stream);
    }

    @Test
    void aTypeOfTheJdkHasTheMembersOfAClassItExtendsThatIsNotPublic() throws IOException {
        Map<String, byte[]> types = JavaApiTypings.jdkTypes(List.of("import { StringBuilder } from \"java:java.lang\";"), List.of());
        JavaApiTypings.Result result = JavaApiTypings.generate(List.of(), List.copyOf(types.values()), name -> name.startsWith("java."), Map.of());

        String lang = result.files().get("java/java.lang.d.ts");
        assertTrue(lang.contains("setLength(arg0: int): void;"), lang);
        assertTrue(!lang.contains("AbstractStringBuilder"), lang);
    }

    @Test
    void theInterfacesATypeOfTheJdkExtendsAreDeclaredWithIt() throws IOException {
        Map<String, byte[]> types = JavaApiTypings.jdkTypes(List.of("import { PreparedStatement } from \"java:java.sql\";",
            "import { ZonedDateTime } from \"java:java.time\";"), List.of());
        JavaApiTypings.Result result = JavaApiTypings.generate(List.of(), List.copyOf(types.values()), name -> name.startsWith("java."), Map.of());

        String sql = result.files().get("java/java.sql.d.ts");
        assertTrue(sql.contains("class PreparedStatement"), sql);
        assertTrue(sql.contains("class Statement"), sql);
        // and what those extend in turn
        assertTrue(sql.contains("class Wrapper"), sql);
        String chrono = result.files().get("java/java.time.chrono.d.ts");
        assertTrue(chrono != null && chrono.contains("class ChronoZonedDateTime"), String.valueOf(result.files().keySet()));
        // not what has nothing to call
        assertTrue(!result.files().containsKey("java/java.io.d.ts"), result.files().keySet().toString());
        // what a method names is still not followed
        assertTrue(!sql.contains("class ResultSet"), sql);
    }

    @Test
    void thePackagesSourcesImportAreReadInEveryFormOfImport() {
        assertEquals(java.util.Set.of("org.slf4j", "java.time", "javax.sql", "example.notices", "com.acme.types", "com.acme.again", "com.acme.loaded"),
            JavaApiTypings.importedPackages(List.of("""
                import { LoggerFactory } from "java:org.slf4j";
                import type { Duration } from 'java:java.time';
                import * as sql from "java:javax.sql";
                """, """
                export { Notice } from "java:example.notices";
                import {
                    Shape,
                    Box
                } from "java:com.acme.types";
                import "java:com.acme.again";
                const loaded = await import("java:com.acme.loaded");
                const text = "java:not.an.import";
                """)));
    }

    @Test
    void aCollectionOfTheJdkImportedByItsNameIsTheTypeTheJavaApiReturns() throws IOException {
        Map<String, byte[]> types = JavaApiTypings.jdkTypes(List.of("import { List, Set, Map } from \"java:java.util\";"), List.of());
        JavaApiTypings.Result result = JavaApiTypings.generate(List.of(), List.copyOf(types.values()), name -> name.startsWith("java."), Map.of());

        String util = result.files().get("java/java.util.d.ts");
        assertTrue(util.contains("export abstract class Set<E = any> {\n        private constructor();\n"), util);
        assertTrue(util.contains("        static of<E = any>(): JavaSet<E>;\n"), util);
        assertTrue(util.contains("export interface Set<E = any> extends JavaSet<E> {}"), util);
        assertTrue(util.contains("export interface Map<K = any, V = any> extends JavaMap<K, V> {}"), util);
        assertTrue(util.contains("export interface List<E = any> extends JavaList<E> {}"), util);
        // and the class has no members of its own, which an object of the helper type would lack
        assertTrue(!util.contains("        add(arg0: E): boolean;"), util);
        // a type the Java type nests is in a namespace of its name, which a type alias could not merge with
        assertTrue(util.contains("export namespace Map {\n        export abstract class Entry<K = any, V = any> {"), util);
        assertTrue(util.contains("static entry<K = any, V = any>(arg0: K, arg1: V): Map.Entry<K, V>;"), util);
    }

    @Test
    void anInterfaceOfTheJdkThatExtendsACollectionKeepsTheOverloadsItInheritsForANameItDeclares() throws IOException {
        Map<String, byte[]> types = JavaApiTypings.jdkTypes(List.of("import { Queue } from \"java:java.util\";"), List.of());
        JavaApiTypings.Result result = JavaApiTypings.generate(List.of(), List.copyOf(types.values()), name -> name.startsWith("java."), Map.of());

        String util = result.files().get("java/java.util.d.ts");
        String queue = util.substring(util.indexOf("class Queue"));
        queue = queue.substring(0, queue.indexOf("\n    }"));
        assertTrue(queue.contains("remove(): E;"), queue);
        // Collection.remove(Object), which TypeScript would otherwise take Queue.remove() to replace
        assertTrue(queue.contains("remove(arg0: any): boolean;"), queue);
    }

    @Test
    void aMethodThatMayReturnNullWhereTheMethodItOverridesDoesNotReturnsWhatThatOneDoes() throws IOException {
        List<byte[]> classes = new java.util.ArrayList<>();
        try (var stream = JdkTypesTest.class.getResourceAsStream("NullableMessage.class")) {
            classes.add(stream.readAllBytes());
        }
        JavaApiTypings.Result result = JavaApiTypings.generate(List.of(), classes, name -> name.startsWith("io.micronaut") || name.startsWith("java."), Map.of());

        String api = result.files().get("java/io.micronaut.typescript.typings.d.ts");
        assertTrue(api.contains("getMessage(): string;"), api);
        assertTrue(api.contains("getDetail(): string | null;"), api);
    }

    @Test
    void aBoundThatTheTypeStandingForAJavaTypeCannotMeetIsLeftOut() throws IOException {
        Map<String, byte[]> types = JavaApiTypings.jdkTypes(List.of("import { TypeVariable } from \"java:java.lang.reflect\";"), List.of());
        JavaApiTypings.Result result = JavaApiTypings.generate(List.of(), List.copyOf(types.values()), name -> name.startsWith("java."), Map.of());

        String reflect = result.files().get("java/java.lang.reflect.d.ts");
        // a Class is a GenericDeclaration to Java, and JavaClass is not one to TypeScript
        assertTrue(reflect.contains("class TypeVariable<D = any>"), reflect);
    }

    @Test
    void aHelperTypeIsImportedByAnotherNameWhereTheModuleDeclaresATypeOfItsName() throws IOException {
        byte[] names;
        try (var stream = JdkTypesTest.class.getResourceAsStream("HelperNames.class");
             var nested = JdkTypesTest.class.getResourceAsStream("HelperNames$JavaList.class")) {
            names = stream.readAllBytes();
            JavaApiTypings.Result result = JavaApiTypings.generate(List.of(), List.of(names, nested.readAllBytes()), name -> name.startsWith("io.micronaut"), Map.of());

            String api = result.files().get("java/io.micronaut.typescript.typings.d.ts");
            assertTrue(api.contains("import type { JavaList as micronaut_JavaList } from \"micronaut\";"), api);
            assertTrue(api.contains("names(): micronaut_JavaList<string>;"), api);
            assertTrue(api.contains("class JavaList"), api);
        }
    }

    @Test
    void aClassWhoseObjectsAreValuesIsTheTypeOfTheValueAndAClassOfIt() throws IOException {
        Map<String, byte[]> types = JavaApiTypings.jdkTypes(List.of("import { Long, String as JavaString, BigDecimal } from \"java:java.lang\";",
            "import { BigDecimal } from \"java:java.math\";"), List.of());
        JavaApiTypings.Result result = JavaApiTypings.generate(List.of(), List.copyOf(types.values()), name -> name.startsWith("java."), Map.of());

        String lang = result.files().get("java/java.lang.d.ts");
        assertTrue(lang.contains("export type String = string;"), lang);
        assertTrue(lang.contains("export const String: JavaClass<string> & {"), lang);
        assertTrue(lang.contains("export type Long = long;"), lang);
        assertTrue(lang.contains("export const Long: JavaClass<long> & {"), lang);
        assertTrue(lang.contains("    readonly TYPE: JavaClass<long>;"), lang);
        assertTrue(lang.contains("    max(arg0: long, arg1: long): long;"), lang);
        // and nothing extends a value: a number is no supertype of BigDecimal
        assertTrue(!result.files().get("java/java.math.d.ts").contains("extends number"), result.files().get("java/java.math.d.ts"));
    }
}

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

import io.micronaut.typescript.typings.members.TakesFunctions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.lang.classfile.ClassFile;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.lang.reflect.AccessFlag;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What the declarations of Java members say: what may be null where a declaration says so, an override that names its
 * parameters otherwise, a functional interface whose method is inherited, a bound imported by another name, and a
 * class of the default package.
 */
class JavaMembersTest {

    private static String members;

    @BeforeAll
    static void generate() throws Exception {
        Path classes = Path.of(TakesFunctions.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        JavaApiTypings.Result result = JavaApiTypings.generate(List.of(classes), name -> name.equals("io.micronaut.typescript.typings.members"), Map.of());
        members = result.files().get("java/io.micronaut.typescript.typings.members.d.ts");
    }

    // the declaration of one class, from its line to the line that closes it
    private static String declarationOf(String name) {
        int start = members.indexOf("class " + name + " ");
        if (start < 0) {
            start = members.indexOf("class " + name + "<");
        }
        int end = members.indexOf("\n    }\n", start);
        assertTrue(start >= 0 && end > start, members);
        return members.substring(start, end);
    }

    @Test
    void aDeclarationThatSaysNullMayBeIsReadAsTheTypeSays() {
        String declared = declarationOf("DeclaredNulls");

        assertTrue(declared.contains("note: string | null;"), declared);
        assertTrue(declared.contains("readonly NONE: string | null;"), declared);
        assertTrue(declared.contains("plain: string;"), declared);
        assertTrue(declared.contains("find(): string | null;"), declared);
        assertTrue(declared.contains("hidden(): string | null;"), declared);
        assertTrue(declared.contains("take(value: string | null, other: string): void;"), declared);
    }

    @Test
    void whatMayBeNullInsideATypeIsReadAsTheTypeSays() {
        String declared = declarationOf("NullsInside");

        assertTrue(declared.contains("field: (string | null)[] | null;"), declared);
        assertTrue(declared.contains("later(id: string): JavaFuture<string | null>;"), declared);
        assertTrue(declared.contains("laterOf(): JavaFuture<T | null>;"), declared);
        assertTrue(declared.contains("list(): JavaList<string> | null;"), declared);
        assertTrue(declared.contains("deep(): JavaMap<string, JavaList<string | null>>;"), declared);
        assertTrue(declared.contains("bound(): JavaList<string | null>;"), declared);
        assertTrue(declared.contains("array(): string[] | null;"), declared);
        assertTrue(declared.contains("elements(): (string | null)[];"), declared);
        assertTrue(declared.contains("inner(): NullsInside.Inner<string | null>;"), declared);
        assertTrue(declared.contains("innerOfOne(): NullsInside.Inner<int>;"), declared);
        assertTrue(declared.contains("inners(): JavaList<NullsInside.Inner<string> | null>;"), declared);
        assertTrue(declared.contains("ReadonlyMap<string | null, int> | { readonly [key: string]: int }"), declared);
        assertTrue(declared.contains("ReadonlySet<string | null>"), declared);
        assertTrue(declared.contains("JavaList<JavaList<string | null>>"), declared);
        assertTrue(declared.contains("(arg0: string) => string | null"), declared);
        assertTrue(declared.contains("all(...values: (string | null)[]): void;"), declared);
        assertTrue(declared.contains("bounded<N extends NullsInside<string | null> | null = any>(value: N): NullsInside.Bounded<NullsInside.Named | null, NullsInside.Named>;"), declared);
        String bounded = declarationOf("Bounded");
        assertTrue(bounded.contains("Bounded<A extends NullsInside.Named | null = any, B extends NullsInside.Named = any>"), bounded);
    }

    @Test
    void anOverrideThatNamesItsParameterOtherwiseIsTheOverloadItOverrides() {
        String declared = declarationOf("Renamed");

        assertTrue(declared.contains("name(other: string): string;"), declared);
        assertFalse(declared.contains("name(id: string)"), declared);
        assertFalse(declared.contains("| null"), declared);
    }

    @Test
    void aFunctionalInterfaceWhoseMethodIsInheritedOrLeftByADefaultTakesAFunction() {
        String declared = declarationOf("TakesFunctions");

        assertTrue(declared.contains("static upper(upper: Upper | ((value: string) => string) | Upper.Required): string;"), declared);
        assertTrue(declared.contains("static repeated(defaulted: Defaulted | ((count: int) => string) | Defaulted.Required): string;"), declared);
        assertTrue(declared.contains("static overloaded(overloaded: Overloaded"), declared);
        assertFalse(declared.contains("overloaded: Overloaded | (("), declared);
        assertTrue(declared.contains("static inheritsBoth(both: InheritsBoth"), declared);
        assertFalse(declared.contains("both: InheritsBoth | (("), declared);
    }

    @Test
    void anOverloadThatTakesASubtypeComesBeforeTheOneThatTakesItsSupertype() {
        String declared = declarationOf("Specific");

        assertOrder(declared, "static made(value: long): int;", "static made(value: any): string;");
        assertOrder(declared, "each(values: JavaList<string>", "each(values: JavaCollection<string>");
        // the compiler would give every argument to an overload whose type is not declared
        assertOrder(declared, "any(values: JavaCollection<string>", "any(values: any): int;");
        assertOrder(declared, "find(first: TextFirst", "find(any: any): string;");
        assertOrder(declared, "find(upper: Upper", "find(any: any): string;");
    }

    private static void assertOrder(String declared, String first, String second) {
        assertTrue(declared.contains(first) && declared.indexOf(first) < declared.indexOf(second), declared);
    }

    @Test
    void aBoundImportedByAnotherNameIsKept() {
        String declared = declarationOf("BoundElsewhere");

        assertTrue(declared.contains("class BoundElsewhere<T extends io_micronaut_typescript_typings_elsewhere_Outline = any>"), declared);
    }

    @Test
    void aClassOfTheDefaultPackageKeepsItsName() throws Exception {
        byte[] loose = ClassFile.of().build(ClassDesc.of("Loose"), type -> type.withFlags(AccessFlag.PUBLIC)
            .withMethodBody("name", MethodTypeDesc.of(ConstantDescs.CD_String), ClassFile.ACC_PUBLIC, code -> code.aconst_null().areturn()));

        JavaApiTypings.Result result = JavaApiTypings.generate(List.of(), List.of(loose), name -> name.isEmpty(), Map.of());

        String declared = String.join("\n", result.files().values());
        assertTrue(declared.contains("class Loose "), declared);
        assertEquals(-1, declared.indexOf("class oose"), declared);
    }
}

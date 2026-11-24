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

import io.micronaut.typescript.processing.TypeScriptIncrement;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

class TypeScriptIncrementalCompileTest {

    @TempDir
    Path work;

    @Test
    void aFileOfTheOutputBelongsToTheSourceOfTheJavaTypeItIsNamedAfter() {
        TypeScriptIncrementalCompile.Owners owners = new TypeScriptIncrementalCompile.Owners();
        owners.add("shop.Book", "shop/books.ts");
        owners.add("shop.BookTargetTypeMapping", "shop/books.ts");
        owners.add("shop.BookStore", "shop/store.ts");
        owners.add("io.micronaut.typescript.functions.$JsFunctionTypes$18b6b3780102ba99", "#functions");

        // the class, what is nested in it, and what Micronaut writes for it
        assertEquals("shop/books.ts", owners.of("shop.Book"));
        assertEquals("shop/books.ts", owners.of("shop.Book$1"));
        assertEquals("shop/books.ts", owners.of("shop.$Book$Definition"));
        assertEquals("shop/books.ts", owners.of("shop.$Book$Definition$Exec"));
        assertEquals("shop/books.ts", owners.of("shop.$Book$Introspection"));
        assertEquals("shop/books.ts", owners.of("shop.Book$Intercepted"));
        assertEquals("shop/books.ts", owners.of("shop.$Book$Intercepted$Definition"));
        assertEquals("shop/books.ts", owners.of("shop.$Book$Expr$method$find$Value$value$2cff8cefdea25c8a"));
        assertEquals("shop/books.ts", owners.of("shop.$BookTargetTypeMapping$Definition"));

        // the longest name counts, and a name that only starts alike is another
        assertEquals("shop/store.ts", owners.of("shop.BookStore"));
        assertEquals("shop/store.ts", owners.of("shop.$BookStore$Definition"));
        assertNull(owners.of("shop.Bookmark"));
        assertNull(owners.of("shop.$Bookmark$Definition"));
        assertNull(owners.of("other.Book"));
        assertNull(owners.of("Book"));

        // the record of the hierarchy of a type belongs to the class that imports the type
        assertEquals("shop/store.ts", owners.of("shop.$Payload$TypeHierarchy$$BookStore"));
        assertEquals("shop/store.ts", owners.of("shop.$$java.util.$ArrayList$TypeHierarchy$$BookStore"));
        assertNull(owners.of("shop.$Book$TypeHierarchy$$Other"));

        // a class whose own name starts with a dollar, and its bean definition
        assertEquals("#functions", owners.of("io.micronaut.typescript.functions.$JsFunctionTypes$18b6b3780102ba99"));
        assertEquals("#functions", owners.of("io.micronaut.typescript.functions.$$JsFunctionTypes$18b6b3780102ba99$Definition"));
    }

    @Test
    void theRecordIsReadAsItWasWritten() throws IOException {
        TypeScriptIncrementalRecord record = new TypeScriptIncrementalRecord("configured");
        record.sources().put("shop/books.ts", new TypeScriptIncrementalRecord.Source("hash", "signature", new TreeSet<>(Set.of("shop/Book.class", "shop/$Book$Definition.class")),
            new TypeScriptIncrement.Facts(Set.of("shop.Book"), Set.of("java.util.List"), Set.of("jakarta.inject Singleton"), Set.of("find", "name"))));
        record.sources().put("shop/empty.ts", new TypeScriptIncrementalRecord.Source("other", "other", new TreeSet<>(), TypeScriptIncrement.Facts.NONE));
        record.aggregates().put("imports", new TreeSet<>(Set.of("META-INF/micronaut/typescript/java.imports")));
        record.visited().add("META-INF/micronaut/http/browser-client.ts");
        record.library().outputs.add("library/Basket.class");
        record.library().facts.stubs().add("library.Basket");
        record.write(work, Map.of());

        TypeScriptIncrementalRecord read = TypeScriptIncrementalRecord.read(work);

        assertNotNull(read);
        assertEquals("configured", read.configuration());
        assertEquals(Set.of("shop/books.ts", "shop/empty.ts"), read.sources().keySet());
        TypeScriptIncrementalRecord.Source books = read.sources().get("shop/books.ts");
        assertEquals("hash", books.hash);
        assertEquals("signature", books.signature);
        assertEquals(Set.of("shop/Book.class", "shop/$Book$Definition.class"), books.outputs);
        assertEquals(new TypeScriptIncrement.Facts(Set.of("shop.Book"), Set.of("java.util.List"), Set.of("jakarta.inject Singleton"), Set.of("find", "name")), books.facts);
        assertEquals(Map.of("imports", Set.of("META-INF/micronaut/typescript/java.imports")), read.aggregates());
        assertEquals(Set.of("META-INF/micronaut/http/browser-client.ts"), read.visited());
        assertEquals(Set.of("library/Basket.class"), read.library().outputs);
        assertEquals(Set.of("library.Basket"), read.library().facts.stubs());
        assertNotNull(TypeScriptIncrementalRecord.stamp(work));

        // a record of another form, and one that is removed, say nothing
        Files.writeString(work.resolve("incremental.record"), "micronaut-typescript-incremental 99\nconfiguration configured\n");
        assertNull(TypeScriptIncrementalRecord.read(work));
        TypeScriptIncrementalRecord.remove(work);
        assertNull(TypeScriptIncrementalRecord.read(work));
        assertNull(TypeScriptIncrementalRecord.stamp(work));
    }
}

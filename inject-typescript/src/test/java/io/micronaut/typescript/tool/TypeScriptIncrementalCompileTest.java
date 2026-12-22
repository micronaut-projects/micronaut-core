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
import java.util.Arrays;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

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
    void aDirectoryIsMovedAsOneOrFileByFile() throws IOException {
        Path stage = work.resolve("stage");
        Files.createDirectories(stage.resolve("shop/inner"));
        Files.writeString(stage.resolve("shop/Book.class"), "book");
        Files.writeString(stage.resolve("shop/inner/Page.class"), "page");

        // what a rename does where both are on one file system
        Path output = work.resolve("output");
        TypeScriptIncrementalCompile.moveTree(stage, output);
        assertFalse(Files.exists(stage));
        assertEquals("book", Files.readString(output.resolve("shop/Book.class")));
        assertEquals("page", Files.readString(output.resolve("shop/inner/Page.class")));

        // and what is done where they are not, which a rename does not cross
        Path other = work.resolve("other");
        TypeScriptIncrementalCompile.copyTree(output, other);
        assertEquals("book", Files.readString(other.resolve("shop/Book.class")));
        assertEquals("page", Files.readString(other.resolve("shop/inner/Page.class")));

        // an output that is there is not written into
        assertThrows(IOException.class, () -> TypeScriptIncrementalCompile.moveTree(output, other));
        assertEquals("book", Files.readString(output.resolve("shop/Book.class")));
    }

    @Test
    void whatAClassDeclaresIsTheSameWhateverItsMethodsDo() throws IOException {
        String source = """
            package base;

            @Deprecated
            public class Salutation {
                public static final String KIND = "plain";
                private int said;

                public String text(String name) {
                    said++;
                    return "Hello " + name;
                }
            }
            """;
        byte[] declared = ClassDeclarations.of(compile("one", source));

        // another body, with other constants and on other lines, and another name of the source file
        byte[] body = compile("two", source.replace("said++;", "said += 2;\n        System.out.println(name);").replace("\"Hello \" + name", "String.join(\" \", \"Hi\", name)"));
        assertFalse(Arrays.equals(compile("one", source), body));
        assertArrayEquals(declared, ClassDeclarations.of(body));

        // what the class declares: a parameter, an annotation, a constant, a field
        assertFalse(Arrays.equals(declared, ClassDeclarations.of(compile("three", source.replace("text(String name)", "text(CharSequence name)")))));
        assertFalse(Arrays.equals(declared, ClassDeclarations.of(compile("four", source.replace("@Deprecated\n", "")))));
        assertFalse(Arrays.equals(declared, ClassDeclarations.of(compile("five", source.replace("\"plain\"", "\"fancy\"")))));
        assertFalse(Arrays.equals(declared, ClassDeclarations.of(compile("six", source.replace("private int said;", "private long said;")))));

        // what is no class file is itself
        byte[] text = "not a class".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        assertArrayEquals(text, ClassDeclarations.of(text));
    }

    private byte[] compile(String directory, String source) throws IOException {
        Path sources = Files.createDirectories(work.resolve(directory + "/src/base"));
        Path file = sources.resolve("Salutation.java");
        Files.writeString(file, source);
        Path classes = Files.createDirectories(work.resolve(directory + "/classes"));
        assertEquals(0, javax.tools.ToolProvider.getSystemJavaCompiler().run(null, null, null, "-proc:none", "-g", "-d", classes.toString(), file.toString()));
        return Files.readAllBytes(classes.resolve("base/Salutation.class"));
    }

    @Test
    void theRecordIsReadAsItWasWritten() throws IOException {
        TypeScriptIncrementalRecord record = new TypeScriptIncrementalRecord("configured");
        record.sources().put("shop/books.ts", new TypeScriptIncrementalRecord.Source("hash", "signature", new TreeSet<>(Set.of("shop/Book.class", "shop/$Book$Definition.class")),
            new TypeScriptIncrement.Facts(Set.of("shop.Book"), Set.of("java.util.List"), Set.of("jakarta.inject Singleton"), Set.of("find", "name"))));
        record.sources().put("shop/empty.ts", new TypeScriptIncrementalRecord.Source("other", "other", new TreeSet<>(), TypeScriptIncrement.Facts.NONE));
        record.aggregates().put("imports", new TreeSet<>(Set.of("META-INF/micronaut/typescript/java.imports")));
        record.visited().add("META-INF/micronaut/http/browser-client.ts");
        record.unowned().add("shop/Catalogue.class");
        record.libraryOutputs().add("library/Basket.class");
        record.libraryStubs().put("library.Basket", "library.Basket");
        record.libraryStubs().put("library.BasketTargetTypeMapping", "library.Basket");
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
        assertEquals(Set.of("shop/Catalogue.class"), read.unowned());
        assertEquals(Set.of("library/Basket.class"), read.libraryOutputs());
        assertEquals(Map.of("library.Basket", "library.Basket", "library.BasketTargetTypeMapping", "library.Basket"), read.libraryStubs());
        assertNotNull(TypeScriptIncrementalRecord.stamp(work));

        // a record of another form, and one that is removed, say nothing
        Files.writeString(work.resolve("incremental.record"), "micronaut-typescript-incremental 1\nconfiguration configured\n");
        assertNull(TypeScriptIncrementalRecord.read(work));
        TypeScriptIncrementalRecord.remove(work);
        assertNull(TypeScriptIncrementalRecord.read(work));
        assertNull(TypeScriptIncrementalRecord.stamp(work));
    }
}

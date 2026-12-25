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

import io.micronaut.typescript.compiler.TypeScriptModel.Annotation;
import io.micronaut.typescript.compiler.TypeScriptModel.ClassValue;
import io.micronaut.typescript.compiler.TypeScriptModel.EnumValue;
import io.micronaut.typescript.compiler.TypeScriptModel.Field;
import io.micronaut.typescript.compiler.TypeScriptModel.JavaImport;
import io.micronaut.typescript.compiler.TypeScriptModel.Method;
import io.micronaut.typescript.compiler.TypeScriptModel.Module;
import io.micronaut.typescript.compiler.TypeScriptModel.Parameter;
import io.micronaut.typescript.compiler.TypeScriptModel.SuperArgument;
import io.micronaut.typescript.compiler.TypeScriptModel.Type;
import io.micronaut.typescript.compiler.TypeScriptModel.TypeKind;
import io.micronaut.typescript.compiler.TypeScriptModel.TypeParameter;
import io.micronaut.typescript.compiler.TypeScriptModel.TypeReference;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The model of a compilation, written as a file and read back.
 */
class TypeScriptModelFileTest {

    @Test
    void aModelIsReadBackAsItWasWritten() throws IOException {
        TypeReference text = TypeReference.of("java.lang.String");
        TypeReference items = new TypeReference("java.util.Map", List.of(text, new TypeReference("T", List.of(), true, true)), false, true, true, true);
        Annotation named = new Annotation("jakarta.inject.Named", Map.of("value", "main"));
        Map<String, Object> members = new LinkedHashMap<>();
        members.put("text", "a \"quoted\" text\nof two lines");
        members.put("flag", true);
        members.put("whole", 7L);
        members.put("small", 3);
        members.put("fraction", 0.25d);
        members.put("type", new ClassValue("java.lang.Runnable"));
        members.put("constant", new EnumValue("java.util.concurrent.TimeUnit", "SECONDS"));
        members.put("nested", named);
        members.put("list", List.of("one", 2L, new ClassValue("java.lang.String"), List.of(named)));
        Annotation rich = new Annotation("app.Rich", members);
        Method constructor = new Method("constructor", false, false, List.of(),
            List.of(new Parameter("name", text.asNullable(), List.of(named)), new Parameter("items", items, List.of())), TypeReference.VOID, List.of());
        Method accessor = new Method("getTitle", false, false, List.of(), List.of(), text, List.of(rich), false, "title");
        Method generic = new Method("first", true, true, List.of(new TypeParameter("E", text), new TypeParameter("F", null)),
            List.of(new Parameter("from", TypeReference.of("java.util.List", new TypeReference("E", List.of(), true, false)), List.of())),
            new TypeReference("E", List.of(), true, false), List.of(), true);
        Type book = new Type("app", "Book", TypeKind.ABSTRACT_CLASS, List.of(new TypeParameter("T", TypeReference.OBJECT)), TypeReference.of("app.Medium", text),
            List.of(TypeReference.of("java.lang.Comparable", TypeReference.of("app.Book"))), List.of(rich, named), constructor, List.of(accessor, generic), List.of(),
            Map.of(), "default", List.of(new Field("#count", TypeReference.of("int"), true, true, false, true, false, List.of()),
                new Field("name", text.asNullable(), false, false, true, false, true, List.of(named))));
        Map<String, Object> values = new LinkedHashMap<>();
        values.put("SMALL", "s");
        values.put("LARGE", 2);
        values.put("HALF", 0.5d);
        Type size = new Type("app", "Size", TypeKind.ENUM, List.of(), null, List.of(), List.of(), null, List.of(), List.of("SMALL", "LARGE", "HALF", "COMPUTED"),
            values, null, List.of());
        Module books = new Module("app/books.ts", "app", List.of(book, size), List.of("counter"), List.of(new JavaImport("jakarta.inject", "Named")),
            Map.of("Book", 4, "Book.constructor", 6), Map.of("Book", List.of(new SuperArgument(SuperArgument.Kind.PARAMETER, "name"),
                new SuperArgument(SuperArgument.Kind.NUMBER, "5"), new SuperArgument(SuperArgument.Kind.OTHER, "a + b"))),
            Map.of("Book", "A book.", "Book.constructor(name)", "Its name."));
        Module empty = new Module("empty.d.ts", "", List.of(), List.of(), List.of(), Map.of(), Map.of(), Map.of());
        Map<String, Module> model = new LinkedHashMap<>();
        model.put("app/books.ts", books);
        model.put("empty.d.ts", empty);

        String file = TypeScriptModelFile.write(model);

        assertEquals(model, TypeScriptModelFile.read(file));
        // a number comes back as the kind of number it was
        Type read = TypeScriptModelFile.read(file).get("app/books.ts").types().get(0);
        assertEquals(Long.class, read.annotations().get(0).members().get("whole").getClass());
        assertEquals(Integer.class, read.annotations().get(0).members().get("small").getClass());
    }

    @Test
    void aFileOfAnotherFormSaysNothing() throws IOException {
        assertTrue(TypeScriptModelFile.read("{\"version\": 0, \"modules\": [{\"file\": \"app/books.ts\", \"package\": \"app\"}]}").isEmpty());
        assertTrue(TypeScriptModelFile.read("[]").isEmpty());
    }
}

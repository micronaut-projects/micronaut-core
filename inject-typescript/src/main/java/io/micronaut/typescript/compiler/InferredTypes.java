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

import io.micronaut.core.annotation.Internal;
import io.micronaut.json.tree.JsonNode;
import io.micronaut.typescript.compiler.api.TscApiClient;
import io.micronaut.typescript.compiler.api.TscResponse;
import io.micronaut.typescript.compiler.api.TscSourceFile;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Writes the types TypeScript infers into a copy of the sources. A method may leave out what it returns and a field
 * what it holds, and the compiler works both out. The model is read from the syntax tree, where a type that is not
 * written is not there. So the checker is asked for the type of every such declaration, and the answer is written
 * into the source as the annotation the author left out: the model is then read from that copy as it is read from
 * any source. Each annotation is written on the line of its declaration, so every line stays the line it was. The
 * JavaScript is emitted from the sources as they were written.
 */
@Internal
final class InferredTypes {

    // an initializer that says its type itself, which the model reads without the checker
    private static final Set<String> LITERALS = Set.of("StringLiteral", "NoSubstitutionTemplateLiteral", "TemplateExpression", "NumericLiteral", "TrueKeyword",
        "FalseKeyword");

    private InferredTypes() {
    }

    /**
     * @param client The compiler
     * @param session The snapshot and the project the sources were checked in
     * @param parsed The sources
     * @return The text of every source that leaves a type out, with the types written in, by the name of its file
     */
    static Map<String, String> write(TscApiClient client, Map<String, Object> session, List<TscSourceFile> parsed) {
        List<Missing> missing = new ArrayList<>();
        for (TscSourceFile file : parsed) {
            for (int statement : file.list(file.root(), "statements")) {
                if (file.is(statement, "ClassDeclaration")) {
                    collect(file, statement, missing);
                }
            }
        }
        if (missing.isEmpty()) {
            return Map.of();
        }
        List<String> handles = new ArrayList<>();
        for (Missing declaration : missing) {
            handles.add(declaration.file().handle(declaration.name()));
        }
        Map<String, Object> params = new LinkedHashMap<>(session);
        params.put("locations", handles);
        JsonNode types = client.request("getTypeAtLocations", params);
        List<Integer> asked = new ArrayList<>();
        List<TscApiClient.Request> requests = new ArrayList<>();
        for (int i = 0; i < missing.size(); i++) {
            JsonNode type = TscResponse.element(types, i);
            JsonNode id = type == null ? null : TscResponse.optional(type, "id");
            if (id != null && id.isNumber()) {
                Map<String, Object> request = new LinkedHashMap<>(session);
                request.put("type", id.getLongValue());
                asked.add(i);
                requests.add(new TscApiClient.Request("typeToString", request));
            }
        }
        List<JsonNode> texts = client.batch(requests);
        Map<TscSourceFile, List<Insertion>> insertions = new LinkedHashMap<>();
        for (int i = 0; i < asked.size(); i++) {
            Missing declaration = missing.get(asked.get(i));
            JsonNode text = texts.get(i);
            String type = text.isString() ? annotation(text.getStringValue(), declaration.returned()) : null;
            if (type != null) {
                insertions.computeIfAbsent(declaration.file(), ignored -> new ArrayList<>()).add(new Insertion(declaration.position(), ": " + type));
            }
        }
        Map<String, String> written = new LinkedHashMap<>();
        insertions.forEach((file, places) -> {
            StringBuilder text = new StringBuilder(file.text());
            // from the end of the file, so that a place is where it was when its turn comes
            places.sort(Comparator.comparingInt(Insertion::position).reversed());
            for (Insertion place : places) {
                text.insert(place.position(), place.text());
            }
            written.put(file.fileName(), text.toString());
        });
        return written;
    }

    // The declarations of a class that leave their type to the compiler
    private static void collect(TscSourceFile file, int declaration, List<Missing> missing) {
        for (int member : file.list(declaration, "members")) {
            int name = file.child(member, "name");
            int body = file.child(member, "body");
            boolean typed = file.child(member, "type") != 0;
            if (file.is(member, "MethodDeclaration") || file.is(member, "Constructor")) {
                for (int parameter : file.list(member, "parameters")) {
                    collectVariable(file, parameter, missing);
                }
            }
            if (name == 0) {
                continue;
            }
            if (file.is(member, "MethodDeclaration") && !typed && body != 0) {
                missing.add(new Missing(file, name, file.pos(body), true));
            } else if (file.is(member, "GetAccessor") && !typed && body != 0) {
                missing.add(new Missing(file, name, file.pos(body), false));
            } else if (file.is(member, "PropertyDeclaration")) {
                collectVariable(file, member, missing);
            }
        }
    }

    // A field or a parameter that starts as something other than a literal, and says no type
    private static void collectVariable(TscSourceFile file, int declaration, List<Missing> missing) {
        int name = file.child(declaration, "name");
        int initializer = file.child(declaration, "initializer");
        if (file.child(declaration, "type") != 0 || initializer == 0 || !file.is(name, "Identifier") && !file.is(name, "PrivateIdentifier")
            || LITERALS.contains(file.kindName(initializer)) || file.child(declaration, "questionToken") != 0 || file.child(declaration, "postfixToken") != 0) {
            return;
        }
        missing.add(new Missing(file, name, file.end(name), false));
    }

    /**
     * @param type The type as the compiler prints it: of a method, the type of the function
     * @param returned Whether the annotation is what the function returns
     * @return What to write as the annotation, or null where what was printed cannot be written back
     */
    static @Nullable String annotation(String type, boolean returned) {
        String text = type.trim();
        if (returned) {
            // (title: string) => Promise<Book | null>, with the type parameters of the method before it
            int start = text.startsWith("<") ? closing(text, 0, '<', '>') + 1 : 0;
            if (start <= 0 && text.startsWith("<") || start >= text.length() || text.charAt(start) != '(') {
                return null;
            }
            int end = closing(text, start, '(', ')');
            if (end < 0 || !text.startsWith(" => ", end + 1)) {
                return null;
            }
            text = text.substring(end + 5).trim();
        }
        // a type the compiler cut short, and anything that would not close what it opens
        if (text.isEmpty() || text.contains("...") || !balanced(text)) {
            return null;
        }
        return text;
    }

    // The index of the bracket that closes the one at an index, or -1
    private static int closing(String text, int from, char open, char close) {
        int depth = 0;
        for (int i = from; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '=' && i + 1 < text.length() && text.charAt(i + 1) == '>') {
                // the arrow of a function type is no bracket
                i++;
            } else if (c == open) {
                depth++;
            } else if (c == close) {
                depth--;
                if (depth == 0) {
                    return i;
                }
            }
        }
        return -1;
    }

    private static boolean balanced(String text) {
        int round = 0;
        int square = 0;
        int curly = 0;
        for (int i = 0; i < text.length(); i++) {
            switch (text.charAt(i)) {
                case '(' -> round++;
                case ')' -> round--;
                case '[' -> square++;
                case ']' -> square--;
                case '{' -> curly++;
                case '}' -> curly--;
                default -> {
                }
            }
            if (round < 0 || square < 0 || curly < 0) {
                return false;
            }
        }
        return round == 0 && square == 0 && curly == 0;
    }

    /**
     * A declaration that leaves its type out.
     *
     * @param file The source it is in
     * @param name Its name, which the checker is asked about
     * @param position Where the annotation is written
     * @param returned Whether the annotation is what a method returns, which the checker gives as part of the type
     *     of the method
     */
    private record Missing(TscSourceFile file, int name, int position, boolean returned) {
    }

    /**
     * What is written into a source.
     *
     * @param position Where
     * @param text The annotation
     */
    private record Insertion(int position, String text) {
    }
}

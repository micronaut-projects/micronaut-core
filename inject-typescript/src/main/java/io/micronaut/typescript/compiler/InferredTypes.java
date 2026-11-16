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
 * written is not there. So the type of every such declaration is written into the source as the annotation the
 * author left out: the model is then read from that copy as it is read from any source. Each annotation is written
 * on the line of its declaration, so every line stays the line it was. The JavaScript is emitted from the sources as
 * they were written.
 *
 * <p>The type is taken from the declarations the compiler emits for the source, where it is written out in full and
 * a type the source does not import is named by the module that exports it. The declarations say nothing of the type
 * of what is private. For that, and wherever the declarations do not tell, the checker is asked for the type and
 * prints it, which names a type by its name alone and cuts a long one short.</p>
 */
@Internal
final class InferredTypes {

    // an initializer that says its type itself, which the model reads without the checker
    private static final Set<String> LITERALS = Set.of("StringLiteral", "NoSubstitutionTemplateLiteral", "TemplateExpression", "NumericLiteral", "TrueKeyword",
        "FalseKeyword");
    private static final String CONSTRUCTOR = "constructor";

    private InferredTypes() {
    }

    /**
     * @param parsed The sources
     * @return The declarations of their classes that leave their type to the compiler
     */
    static List<Missing> missing(List<TscSourceFile> parsed) {
        List<Missing> missing = new ArrayList<>();
        for (TscSourceFile file : parsed) {
            for (int statement : file.list(file.root(), "statements")) {
                if (file.is(statement, "ClassDeclaration")) {
                    collect(file, statement, missing);
                }
            }
        }
        return missing;
    }

    /**
     * @param client The compiler
     * @param session The snapshot and the project the sources were checked in
     * @param missing The declarations that leave their type out
     * @param declarations The declarations the compiler emitted for a source, parsed, by the name of the file of the
     *     source
     * @return The text of every source that leaves a type out, with the types written in, by the name of its file
     */
    static Map<String, String> write(TscApiClient client, Map<String, Object> session, List<Missing> missing, Map<String, TscSourceFile> declarations) {
        if (missing.isEmpty()) {
            return Map.of();
        }
        Map<TscSourceFile, List<Insertion>> insertions = new LinkedHashMap<>();
        List<Missing> undeclared = new ArrayList<>();
        for (Missing declaration : missing) {
            TscSourceFile emitted = declarations.get(declaration.file().fileName());
            String type = emitted == null ? null : declared(emitted, declaration);
            if (type != null) {
                insertions.computeIfAbsent(declaration.file(), ignored -> new ArrayList<>()).add(new Insertion(declaration.position(), ": " + type));
            } else {
                undeclared.add(declaration);
            }
        }
        if (!undeclared.isEmpty()) {
            print(client, session, undeclared, insertions);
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

    // Asks the checker for the type of each declaration, and writes what it prints
    private static void print(TscApiClient client, Map<String, Object> session, List<Missing> missing, Map<TscSourceFile, List<Insertion>> insertions) {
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
        for (int i = 0; i < asked.size(); i++) {
            Missing declaration = missing.get(asked.get(i));
            JsonNode text = texts.get(i);
            String type = text.isString() ? annotation(text.getStringValue(), declaration.kind() == Kind.RETURN) : null;
            if (type != null) {
                insertions.computeIfAbsent(declaration.file(), ignored -> new ArrayList<>()).add(new Insertion(declaration.position(), ": " + type));
            }
        }
    }

    // The type the emitted declarations give a declaration, as it is written there, on one line. Null where they
    // do not say: for what is private, for a method with several signatures, for a class without a name.
    private static @Nullable String declared(TscSourceFile emitted, Missing missing) {
        if (missing.owner() == null || missing.member() == null) {
            return null;
        }
        for (int statement : emitted.list(emitted.root(), "statements")) {
            if (!emitted.is(statement, "ClassDeclaration") || !missing.owner().equals(emitted.text(emitted.child(statement, "name")))) {
                continue;
            }
            int found = 0;
            for (int member : emitted.list(statement, "members")) {
                boolean named = emitted.is(member, "Constructor") ? CONSTRUCTOR.equals(missing.member()) && missing.kind() == Kind.PARAMETER
                    : missing.member().equals(emitted.text(emitted.child(member, "name"))) && isStatic(emitted, member) == missing.isStatic();
                boolean kind = switch (missing.kind()) {
                    case RETURN -> emitted.is(member, "MethodDeclaration");
                    case GETTER -> emitted.is(member, "GetAccessor") || emitted.is(member, "PropertyDeclaration");
                    case PROPERTY -> emitted.is(member, "PropertyDeclaration");
                    case PARAMETER -> emitted.is(member, "MethodDeclaration") || emitted.is(member, "Constructor");
                    case SETTER -> emitted.is(member, "SetAccessor");
                };
                if (named && kind) {
                    if (found != 0) {
                        // several signatures of one name: none of them is the one that was written
                        return null;
                    }
                    found = member;
                }
            }
            if (found == 0) {
                return null;
            }
            int declaration = found;
            if (missing.kind() == Kind.PARAMETER || missing.kind() == Kind.SETTER) {
                List<Integer> parameters = emitted.list(found, "parameters");
                if (missing.parameter() >= parameters.size()) {
                    return null;
                }
                declaration = parameters.get(missing.parameter());
            }
            int type = emitted.child(declaration, "type");
            if (type == 0) {
                return null;
            }
            // a type the declarations write over several lines, as an object type, is one line in the source
            String text = emitted.sourceText(type).strip().replaceAll("\\s*\\R\\s*", " ");
            return text.isEmpty() || text.contains("//") ? null : text;
        }
        return null;
    }

    private static boolean isStatic(TscSourceFile file, int member) {
        return has(file, member, "StaticKeyword");
    }

    private static boolean has(TscSourceFile file, int member, String keyword) {
        for (int modifier : file.list(member, "modifiers")) {
            if (file.is(modifier, keyword)) {
                return true;
            }
        }
        return false;
    }

    // The declarations of a class that leave their type to the compiler
    private static void collect(TscSourceFile file, int declaration, List<Missing> missing) {
        String owner = file.text(file.child(declaration, "name"));
        for (int member : file.list(declaration, "members")) {
            int name = file.child(member, "name");
            int body = file.child(member, "body");
            boolean typed = file.child(member, "type") != 0;
            boolean isStatic = isStatic(file, member);
            String memberName = file.is(member, "Constructor") ? CONSTRUCTOR : name == 0 || !file.is(name, "Identifier") ? null : file.text(name);
            // a private method is none Java knows of, so what it returns and takes is of no interest to the model
            if (!file.is(member, "PropertyDeclaration") && has(file, member, "PrivateKeyword")) {
                continue;
            }
            if (file.is(member, "SetAccessor")) {
                // what an accessor is assigned is, where it does not say, what the accessor of the same name reads
                List<Integer> parameters = file.list(member, "parameters");
                int assigned = parameters.size() == 1 ? file.child(parameters.get(0), "name") : 0;
                if (assigned != 0 && file.is(assigned, "Identifier") && file.child(parameters.get(0), "type") == 0) {
                    missing.add(new Missing(file, assigned, file.end(assigned), Kind.SETTER, owner, memberName, isStatic, 0));
                }
                continue;
            }
            if (file.is(member, "MethodDeclaration") || file.is(member, "Constructor")) {
                List<Integer> parameters = file.list(member, "parameters");
                for (int i = 0; i < parameters.size(); i++) {
                    collectVariable(file, parameters.get(i), missing, owner, memberName, Kind.PARAMETER, isStatic, i);
                }
            }
            if (name == 0) {
                continue;
            }
            if (file.is(member, "MethodDeclaration") && !typed && body != 0) {
                missing.add(new Missing(file, name, file.pos(body), Kind.RETURN, owner, memberName, isStatic, 0));
            } else if (file.is(member, "GetAccessor") && !typed && body != 0) {
                missing.add(new Missing(file, name, file.pos(body), Kind.GETTER, owner, memberName, isStatic, 0));
            } else if (file.is(member, "PropertyDeclaration")) {
                collectVariable(file, member, missing, owner, memberName, Kind.PROPERTY, isStatic, 0);
            }
        }
    }

    // A field or a parameter that starts as something other than a literal, and says no type
    private static void collectVariable(TscSourceFile file, int declaration, List<Missing> missing, @Nullable String owner, @Nullable String member, Kind kind,
                                        boolean isStatic, int parameter) {
        int name = file.child(declaration, "name");
        int initializer = file.child(declaration, "initializer");
        if (file.child(declaration, "type") != 0 || initializer == 0 || !file.is(name, "Identifier") && !file.is(name, "PrivateIdentifier")
            || LITERALS.contains(file.kindName(initializer)) || file.child(declaration, "questionToken") != 0 || file.child(declaration, "postfixToken") != 0) {
            return;
        }
        missing.add(new Missing(file, name, file.end(name), kind, owner, member, isStatic, parameter));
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
     * What a declaration that leaves its type out is.
     */
    enum Kind {
        /** What a method returns, which the checker gives as part of the type of the method. */
        RETURN,
        /** What an accessor reads. */
        GETTER,
        /** A field. */
        PROPERTY,
        /** A parameter of a method or of the constructor. */
        PARAMETER,
        /** What an accessor is assigned. */
        SETTER
    }

    /**
     * A declaration that leaves its type out.
     *
     * @param file The source it is in
     * @param name Its name, which the checker is asked about
     * @param position Where the annotation is written
     * @param kind What it is
     * @param owner The name of the class it is a member of, if the class has one
     * @param member The name of the member: of the method a parameter is of, {@code constructor} for the constructor.
     *     Null where the name is not a plain one.
     * @param isStatic Whether the member is static
     * @param parameter For a parameter, which one it is of its method, counted from zero
     */
    record Missing(TscSourceFile file, int name, int position, Kind kind, @Nullable String owner, @Nullable String member, boolean isStatic, int parameter) {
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

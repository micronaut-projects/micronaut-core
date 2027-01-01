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
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;

/**
 * Writes the types TypeScript infers into a copy of the sources. A method may leave out what it returns and a field
 * what it holds, and the compiler works both out. The model is read from the syntax tree, where a type that is not
 * written is not there. So the type of every such declaration is written into the source as the annotation the
 * author left out: the model is then read from that copy as it is read from any source. Each annotation is written
 * on the line of its declaration, so every line stays the line it was. The JavaScript is emitted from the sources as
 * they were written.
 *
 * <p>The checker is asked for the type of each declaration and prints it as it would write it at the declaration:
 * in full, however long, and with a type the source does not import named by the module that exports it.</p>
 *
 * <p>To the checker an {@code int} is a {@code number}, so what it prints for a field that starts as what a method
 * declared as {@code int} returns is {@code number}. Where it prints that, the declaration the value comes from is
 * looked up, and if that one says {@code int} or {@code long}, so does the annotation. The length of an array or of a
 * string and the size of a {@code Map} or a {@code Set} are whole numbers by nature, and an {@code int}.</p>
 */
@Internal
final class InferredTypes {

    private static final String EXPRESSION = "expression";
    private static final String IDENTIFIER = "Identifier";
    private static final String METHOD_DECLARATION = "MethodDeclaration";
    private static final String GET_ACCESSOR = "GetAccessor";
    private static final String PROPERTY_DECLARATION = "PropertyDeclaration";

    // an initializer that says its type itself, which the model reads without the checker
    private static final Set<String> LITERALS = Set.of("StringLiteral", "NoSubstitutionTemplateLiteral", "TemplateExpression", "NumericLiteral", "TrueKeyword",
        "FalseKeyword");
    // a function or a class within a method, whose return statements are not those of the method
    private static final Set<String> SCOPES = Set.of("FunctionDeclaration", "FunctionExpression", "ArrowFunction", METHOD_DECLARATION, GET_ACCESSOR,
        "SetAccessor", "Constructor", "ClassDeclaration", "ClassExpression");
    // the declarations that say the type of what they declare
    private static final Set<String> TYPED = Set.of(PROPERTY_DECLARATION, "PropertySignature", "Parameter", "VariableDeclaration", GET_ACCESSOR);
    // the numbers of Java that are a number to TypeScript, as the helper module names them
    private static final Set<String> NUMBERS = Set.of("int", "long");
    // the properties of the types of JavaScript that count what is in them, and the files that declare those types
    private static final Set<String> LENGTHS = Set.of("length", "size");
    private static final Pattern LIBRARY = Pattern.compile("[/\\\\]lib\\.es[\\w.]*\\.d\\.ts$");
    private static final Pattern LINE_BREAK = Pattern.compile("\\s*\\R\\s*");
    private static final String NUMBER = "number";
    private static final String PROMISE = "Promise<";
    private static final String PROMISED = PROMISE + NUMBER + ">";
    // NodeFlags.Const, on the list a declaration of a variable is in
    private static final int CONST = 2;
    // how many constants in a row a value is followed through
    private static final int ROUNDS = 4;
    private static final String HELPER_IMPORT = "import(\"micronaut\").";
    // TypeFormatFlags.NoTruncation: a type is printed in full, however long
    private static final int NO_TRUNCATION = 1;
    private static final String LOCATION = "location";
    private static final String TYPE = "type";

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
     * @param sources Gives a file of the project, parsed, for the path the compiler knows it by. Null for a file
     *     that is not worth parsing for the type of one declaration.
     * @param more What else is written into the sources, by the source: see {@link PackageTypes}
     * @return The text of every source that something is written into, by the name of its file
     */
    static Map<String, String> write(TscApiClient client, Map<String, Object> session, List<Missing> missing, Function<String, @Nullable TscSourceFile> sources,
                                     Map<TscSourceFile, List<Edit>> more) {
        Map<TscSourceFile, List<Edit>> edits = new LinkedHashMap<>();
        more.forEach((file, places) -> edits.put(file, new ArrayList<>(places)));
        if (!missing.isEmpty()) {
            @Nullable String[] types = print(client, session, missing);
            narrow(client, session, missing, types, sources);
            for (int i = 0; i < types.length; i++) {
                if (types[i] != null) {
                    Missing declaration = missing.get(i);
                    edits.computeIfAbsent(declaration.file(), ignored -> new ArrayList<>()).add(new Edit(declaration.position(), declaration.position(), ": " + types[i]));
                }
            }
        }
        Map<String, String> written = new LinkedHashMap<>();
        edits.forEach((file, places) -> {
            StringBuilder text = new StringBuilder(file.text());
            // from the end of the file, so that a place is where it was when its turn comes
            places.sort(Comparator.comparingInt(Edit::start).reversed());
            for (Edit place : places) {
                text.replace(place.start(), place.end(), place.text());
            }
            written.put(file.fileName(), text.toString());
        });
        return written;
    }

    // Asks the checker for the type of each declaration, and has it printed as it would be written there. Null for
    // a declaration whose type cannot be written back.
    private static @Nullable String[] print(TscApiClient client, Map<String, Object> session, List<Missing> missing) {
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
            Long id = id(TscResponse.element(types, i));
            if (id != null) {
                Missing declaration = missing.get(i);
                asked.add(i);
                requests.add(printed(session, id, declaration.file().handle(declaration.declaration())));
            }
        }
        List<JsonNode> texts = client.batch(requests);
        @Nullable String[] printed = new String[missing.size()];
        for (int i = 0; i < asked.size(); i++) {
            JsonNode text = texts.get(i);
            int index = asked.get(i);
            printed[index] = text.isString() ? annotation(text.getStringValue(), missing.get(index).kind() == Kind.RETURN) : null;
        }
        return printed;
    }

    // The request that prints a type as it is written at a declaration: in full, and with a type that is not
    // imported there named by its module
    private static TscApiClient.Request printed(Map<String, Object> session, long type, String location) {
        Map<String, Object> request = new LinkedHashMap<>(session);
        request.put(TYPE, type);
        request.put("flags", NO_TRUNCATION);
        request.put(LOCATION, location);
        return new TscApiClient.Request("typeToString", request);
    }

    private static @Nullable Long id(@Nullable JsonNode node) {
        JsonNode id = node == null || !node.isObject() ? null : TscResponse.optional(node, "id");
        return id != null && id.isNumber() ? id.getLongValue() : null;
    }

    // Writes int or long where the checker printed number, and everything the value is taken from is declared as
    // the one or the other: what a method returns, a field, a parameter, also one whose own type was left out
    private static void narrow(TscApiClient client, Map<String, Object> session, List<Missing> missing, @Nullable String[] types,
                               Function<String, @Nullable TscSourceFile> sources) {
        Map<Integer, List<Origin>> origins = new LinkedHashMap<>();
        List<Origin> pending = new ArrayList<>();
        for (int i = 0; i < types.length; i++) {
            Missing declaration = missing.get(i);
            TscSourceFile file = declaration.file();
            boolean returns = declaration.kind() == Kind.RETURN || declaration.kind() == Kind.GETTER;
            // what an async method returns is a promise of what its body returns
            boolean number = NUMBER.equals(types[i]) || PROMISED.equals(types[i]) && returns && has(file, declaration.declaration(), "AsyncKeyword");
            if (!number || declaration.value() == 0) {
                continue;
            }
            List<Integer> values = new ArrayList<>();
            if (!returns) {
                values.add(declaration.value());
            } else if (!returned(file, declaration.value(), values)) {
                continue;
            }
            List<Origin> from = new ArrayList<>();
            for (int value : values) {
                origins(file, value, from);
            }
            if (!from.isEmpty()) {
                origins.put(i, from);
                pending.addAll(from);
            }
        }
        // a constant is looked through to what it starts as, which may be a constant again
        for (int round = 0; round < ROUNDS && !pending.isEmpty(); round++) {
            List<Origin> calls = new ArrayList<>();
            List<Origin> names = new ArrayList<>();
            for (Origin origin : pending) {
                if (origin.file.is(origin.expression, "CallExpression")) {
                    calls.add(origin);
                } else if (origin.file.is(origin.expression, IDENTIFIER) || origin.file.is(origin.expression, "PropertyAccessExpression")) {
                    names.add(origin);
                }
            }
            called(client, session, calls);
            pending = named(client, session, names, sources);
        }
        // a declaration whose value comes from one that leaves its type out as well waits for that one
        Map<String, Integer> declarations = new LinkedHashMap<>();
        for (int i = 0; i < types.length; i++) {
            Missing declaration = missing.get(i);
            declarations.put(declaration.file().handle(declaration.declaration()), i);
        }
        boolean changed = !origins.isEmpty();
        while (changed) {
            changed = false;
            Iterator<Map.Entry<Integer, List<Origin>>> waiting = origins.entrySet().iterator();
            while (waiting.hasNext()) {
                Map.Entry<Integer, List<Origin>> entry = waiting.next();
                String number = null;
                boolean same = true;
                for (Origin origin : entry.getValue()) {
                    String declared = origin.number(types, declarations);
                    same &= declared != null && (number == null || number.equals(declared));
                    number = declared;
                }
                if (same && number != null) {
                    // named by the module, so that the source need not import it
                    String type = HELPER_IMPORT + number;
                    types[entry.getKey()] = NUMBER.equals(types[entry.getKey()]) ? type : PROMISE + type + ">";
                    waiting.remove();
                    changed = true;
                }
            }
        }
    }

    // Where a value comes from: the value itself, or either one of a condition
    private static void origins(TscSourceFile file, int value, List<Origin> origins) {
        int expression = value;
        boolean awaited = false;
        while (true) {
            int inner = 0;
            if (file.is(expression, "ParenthesizedExpression") || file.is(expression, "NonNullExpression")) {
                // brackets and an exclamation mark say nothing of where a value is from
                inner = file.child(expression, EXPRESSION);
            } else if (file.is(expression, "AwaitExpression")) {
                inner = file.child(expression, EXPRESSION);
                awaited = inner != 0;
            }
            if (inner == 0) {
                break;
            }
            expression = inner;
        }
        if (file.is(expression, "ConditionalExpression") && !awaited) {
            origins(file, file.child(expression, "whenTrue"), origins);
            origins(file, file.child(expression, "whenFalse"), origins);
        } else {
            origins.add(new Origin(file, expression, awaited));
        }
    }

    // What a call gives is what the method it resolves to is declared to return
    private static void called(TscApiClient client, Map<String, Object> session, List<Origin> calls) {
        List<TscApiClient.Request> requests = new ArrayList<>();
        for (Origin call : calls) {
            requests.add(at("getResolvedSignature", session, call.file.handle(call.expression)));
        }
        List<JsonNode> signatures = client.batch(requests);
        List<Origin> resolved = new ArrayList<>();
        requests = new ArrayList<>();
        for (int i = 0; i < calls.size(); i++) {
            JsonNode signature = signatures.get(i);
            JsonNode declaration = signature.isObject() ? TscResponse.optional(signature, "declaration") : null;
            String handle = declaration != null && declaration.isString() ? TscSourceFile.requestHandle(declaration.getStringValue()) : null;
            if (handle != null) {
                calls.get(i).declaration = handle;
                resolved.add(calls.get(i));
                requests.add(at("getTypeAtLocation", session, handle));
            }
        }
        List<JsonNode> types = client.batch(requests);
        List<Origin> typed = new ArrayList<>();
        requests = new ArrayList<>();
        for (int i = 0; i < resolved.size(); i++) {
            Long id = id(types.get(i));
            String declaration = resolved.get(i).declaration;
            if (id != null && declaration != null) {
                typed.add(resolved.get(i));
                requests.add(printed(session, id, declaration));
            } else {
                resolved.get(i).declaration = null;
            }
        }
        List<JsonNode> texts = client.batch(requests);
        for (int i = 0; i < typed.size(); i++) {
            JsonNode text = texts.get(i);
            String returned = text.isString() ? annotation(text.getStringValue(), true) : null;
            if (returned == null) {
                typed.get(i).declaration = null;
            } else if (!NUMBER.equals(returned) && !PROMISED.equals(returned)) {
                // otherwise a method that leaves out what it returns: what is worked out for it is what the call gives
                typed.get(i).type = returned;
            }
        }
    }

    // What a name gives is what its declaration says, read from the source the declaration is in. A constant that
    // says no type is what it starts as: those values are returned, to be looked up in turn.
    private static List<Origin> named(TscApiClient client, Map<String, Object> session, List<Origin> names, Function<String, @Nullable TscSourceFile> sources) {
        List<TscApiClient.Request> requests = new ArrayList<>();
        for (Origin name : names) {
            requests.add(at("getSymbolAtLocation", session, name.file.handle(name.expression)));
        }
        List<Origin> constants = new ArrayList<>();
        List<JsonNode> symbols = client.batch(requests);
        for (int i = 0; i < names.size(); i++) {
            JsonNode symbol = symbols.get(i);
            JsonNode declaration = symbol.isObject() ? TscResponse.optional(symbol, "valueDeclaration") : null;
            if (declaration == null || !declaration.isString()) {
                continue;
            }
            // a handle in a response is the index of the node, its kind, the identifier of its file and the path of
            // its file; one in a request the index and the identifier
            String handle = TscSourceFile.requestHandle(declaration.getStringValue());
            String path = TscSourceFile.handlePath(declaration.getStringValue());
            if (handle == null || path == null) {
                continue;
            }
            Origin named = names.get(i);
            if (named.file.is(named.expression, "PropertyAccessExpression") && LIBRARY.matcher(path).find()
                && LENGTHS.contains(String.valueOf(named.file.text(named.file.child(named.expression, "name"))))) {
                named.type = "int";
                continue;
            }
            TscSourceFile file = sources.apply(path);
            int node;
            try {
                node = Integer.parseInt(handle.substring(0, handle.indexOf('.')));
            } catch (NumberFormatException e) {
                continue;
            }
            if (file == null || node <= 0 || node >= file.nodeCount() || !TYPED.contains(file.kindName(node))) {
                continue;
            }
            Origin name = names.get(i);
            int type = file.child(node, TYPE);
            int initializer = file.child(node, "initializer");
            if (type != 0) {
                name.type = file.sourceText(type).strip();
            } else if (!file.is(node, "VariableDeclaration")) {
                name.declaration = handle;
            } else if (initializer != 0 && isConstant(file, node)) {
                List<Origin> from = new ArrayList<>();
                origins(file, initializer, from);
                if (from.size() == 1) {
                    name.from = from.get(0);
                    constants.add(from.get(0));
                }
            }
        }
        return constants;
    }

    // Whether a variable is declared with const: the list of declarations it is in says so
    private static boolean isConstant(TscSourceFile file, int variable) {
        int list = file.parent(variable);
        while (list != 0 && !file.is(list, "VariableDeclarationList")) {
            if (file.kind(list) != TscSourceFile.NODE_LIST) {
                return false;
            }
            list = file.parent(list);
        }
        return list != 0 && (file.flags(list) & CONST) != 0;
    }

    private static TscApiClient.Request at(String method, Map<String, Object> session, String location) {
        Map<String, Object> request = new LinkedHashMap<>(session);
        request.put(LOCATION, location);
        return new TscApiClient.Request(method, request);
    }

    // The values a body returns. False where it returns without one, which is no number.
    private static boolean returned(TscSourceFile file, int node, List<Integer> values) {
        for (int child : file.children(node)) {
            if (file.is(child, "ReturnStatement")) {
                int value = file.child(child, EXPRESSION);
                if (value == 0) {
                    return false;
                }
                values.add(value);
            } else if (!SCOPES.contains(file.kindName(child)) && !returned(file, child, values)) {
                return false;
            }
        }
        return true;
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
        for (int member : file.list(declaration, "members")) {
            int name = file.child(member, "name");
            int body = file.child(member, "body");
            boolean typed = file.child(member, TYPE) != 0;
            // a private method is none Java knows of, so what it returns and takes is of no interest to the model
            if (!file.is(member, PROPERTY_DECLARATION) && has(file, member, "PrivateKeyword")) {
                continue;
            }
            if (file.is(member, "SetAccessor")) {
                // what an accessor is assigned is, where it does not say, what the accessor of the same name reads
                List<Integer> parameters = file.list(member, "parameters");
                int assigned = parameters.size() == 1 ? file.child(parameters.get(0), "name") : 0;
                if (assigned != 0 && file.is(assigned, IDENTIFIER) && file.child(parameters.get(0), TYPE) == 0) {
                    missing.add(new Missing(file, assigned, file.end(assigned), Kind.SETTER, parameters.get(0), 0));
                }
                continue;
            }
            if (file.is(member, METHOD_DECLARATION) || file.is(member, "Constructor")) {
                for (int parameter : file.list(member, "parameters")) {
                    collectVariable(file, parameter, missing, Kind.PARAMETER);
                }
            }
            if (name == 0) {
                continue;
            }
            if (file.is(member, METHOD_DECLARATION) && !typed && body != 0) {
                missing.add(new Missing(file, name, file.pos(body), Kind.RETURN, member, body));
            } else if (file.is(member, GET_ACCESSOR) && !typed && body != 0) {
                missing.add(new Missing(file, name, file.pos(body), Kind.GETTER, member, body));
            } else if (file.is(member, PROPERTY_DECLARATION)) {
                collectVariable(file, member, missing, Kind.PROPERTY);
            }
        }
    }

    // A field or a parameter that starts as something other than a literal, and says no type
    private static void collectVariable(TscSourceFile file, int declaration, List<Missing> missing, Kind kind) {
        int name = file.child(declaration, "name");
        int initializer = file.child(declaration, "initializer");
        if (file.child(declaration, TYPE) != 0 || initializer == 0 || !file.is(name, IDENTIFIER) && !file.is(name, "PrivateIdentifier")
            || LITERALS.contains(file.kindName(initializer)) || file.child(declaration, "questionToken") != 0 || file.child(declaration, "postfixToken") != 0) {
            return;
        }
        missing.add(new Missing(file, name, file.end(name), kind, declaration, initializer));
    }

    /**
     * @param type The type as the compiler prints it: of a method, the type of the function
     * @param returned Whether the annotation is what the function returns
     * @return What to write as the annotation, or null where what was printed cannot be written back
     */
    static @Nullable String annotation(String type, boolean returned) {
        // on one line, as it is written on the line of the declaration, which every line after keeps
        String text = LINE_BREAK.matcher(type.trim()).replaceAll(" ");
        // the type is read with the text of each literal type left out: "a)b" holds no bracket
        String code = withoutLiterals(text);
        if (returned) {
            // (title: string) => Promise<Book | null>, with the type parameters of the method before it
            int start = code.startsWith("<") ? closing(code, 0, '<', '>') + 1 : 0;
            if (start <= 0 && code.startsWith("<") || start >= code.length() || code.charAt(start) != '(') {
                return null;
            }
            int end = closing(code, start, '(', ')');
            if (end < 0 || !code.startsWith(" => ", end + 1)) {
                return null;
            }
            text = text.substring(end + 5).trim();
            code = withoutLiterals(text);
        }
        // a type the compiler left a part of out, and anything that would not close what it opens
        if (text.isEmpty() || elided(code) || !balanced(code)) {
            return null;
        }
        return text;
    }

    // The text with what is between the quotes of each literal type, a string or a template, written as letters of
    // the same number
    private static String withoutLiterals(String text) {
        char[] code = text.toCharArray();
        char quote = 0;
        for (int i = 0; i < code.length; i++) {
            char c = code[i];
            if (quote == 0) {
                quote = c == '"' || c == '\'' || c == '`' ? c : 0;
            } else if (c == quote) {
                quote = 0;
            } else {
                if (c == '\\' && i + 1 < code.length) {
                    code[i++] = 'x';
                }
                code[i] = 'x';
            }
        }
        return new String(code);
    }

    // Whether the compiler left a part of a type out: three dots that are not those before the name of a parameter
    // or the type of an element that takes the rest, or a comment in place of a type
    private static boolean elided(String text) {
        if (text.contains("/*")) {
            return true;
        }
        for (int at = text.indexOf("..."); at >= 0; at = text.indexOf("...", at + 3)) {
            int after = at + 3;
            if (after >= text.length() || !Character.isJavaIdentifierStart(text.charAt(after))) {
                return true;
            }
        }
        return false;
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
     * @param declaration The declaration itself: the method, the accessor, the field or the parameter
     * @param value Where its value comes from: what a field or a parameter starts as, the body of a method or of an
     *     accessor. Zero for what an accessor is assigned.
     */
    record Missing(TscSourceFile file, int name, int position, Kind kind, int declaration, int value) {
    }

    /**
     * Where a value comes from.
     */
    private static final class Origin {
        private final TscSourceFile file;
        /** The expression, without brackets and without the keyword that awaits it. */
        private final int expression;
        /** Whether the value is what the expression gives once it is awaited. */
        private final boolean awaited;
        /** The declaration the expression resolves to, where that one leaves its type out too. */
        private @Nullable String declaration;
        /** The type the declaration says, or the method is declared to return. */
        private @Nullable String type;
        /** What the constant that the expression names starts as. */
        private @Nullable Origin from;

        Origin(TscSourceFile file, int expression, boolean awaited) {
            this.file = file;
            this.expression = expression;
            this.awaited = awaited;
        }

        // int or long, if that is what the value is declared as. Null if it is not, or not known yet.
        @Nullable String number(@Nullable String[] types, Map<String, Integer> declarations) {
            if (from != null) {
                String number = from.number(types, declarations);
                return awaited ? null : number;
            }
            String declared = declared(types, declarations);
            return declared != null && NUMBERS.contains(declared) ? declared : null;
        }

        // The type the value is declared as, once it is awaited. Null if it is not known yet.
        private @Nullable String declared(@Nullable String[] types, Map<String, Integer> declarations) {
            Integer inferred = type == null && declaration != null ? declarations.get(declaration) : null;
            String declared = inferred == null ? type : types[inferred];
            if (declared != null && awaited && declared.startsWith(PROMISE) && declared.endsWith(">")) {
                // what is awaited is what the promise is of. What is no promise is itself.
                declared = declared.substring(PROMISE.length(), declared.length() - 1);
            }
            if (declared != null && declared.startsWith(HELPER_IMPORT)) {
                declared = declared.substring(HELPER_IMPORT.length());
            }
            return declared;
        }
    }

    /**
     * What is written into a source.
     *
     * @param start Where it starts
     * @param end Where what it replaces ends: the start, for what is only added
     * @param text What is written
     */
    record Edit(int start, int end, String text) {
    }
}

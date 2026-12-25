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
import io.micronaut.typescript.compiler.SourceWraps.Wrap;
import io.micronaut.typescript.compiler.api.TscApiClient;
import io.micronaut.typescript.compiler.api.TscResponse;
import io.micronaut.typescript.compiler.api.TscSourceFile;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Marks each {@code await} of a value the declarations type as {@code JavaSinglePublisher}: a publisher of one result,
 * which a Java method that is {@code @SingleResult} returns, as {@code HttpClient.retrieve} does. Awaiting a publisher
 * that JavaScript cannot tell is of one result gives the publisher; the declarations promise the result. The operand
 * goes through a function of the run time, which makes a promise of the first item of a Java publisher, and hands
 * anything else back as it is: {@code await client.retrieve(url)} is emitted as
 * {@code await __micronautSingle(client.retrieve(url))}.
 *
 * <p>The checker says the type of each operand. The change is made to the copy of the sources the JavaScript is
 * emitted from, on the line of the {@code await}, so every line stays the line it was. It is the innermost of
 * what is put around an operand: the publisher is made a promise before anything else looks at it.</p>
 */
@Internal
final class SinglePublisherAwaits {

    /** The function of the run time an operand goes through. */
    static final String FUNCTION = "__micronautSingle";
    // Mono is the type of Reactor where a source writes it, whatever name it imports it by
    private static final Set<String> SINGLE_PUBLISHERS = Set.of("JavaSinglePublisher", "Mono");
    // the type in full, and an alias as the type it stands for
    private static final int NO_TRUNCATION = 1;
    private static final int IN_TYPE_ALIAS = 0x800000;
    // inside what ContextAwaits puts around the same operand
    private static final int RANK = 2;

    private SinglePublisherAwaits() {
    }

    /**
     * Marks the awaits of publishers of one result in the sources to emit.
     *
     * @param client The client of the compiler
     * @param session The snapshot and project the sources were checked in
     * @param parsed The sources as the compiler parsed them
     * @param files The files to emit JavaScript for
     * @return What is put around the operand of each such await, by the file
     */
    static Map<String, List<Wrap>> marked(TscApiClient client, Map<String, Object> session, List<TscSourceFile> parsed, Set<String> files) {
        List<TscSourceFile> sources = new ArrayList<>();
        List<Integer> operands = new ArrayList<>();
        for (TscSourceFile file : parsed) {
            if (!files.contains(file.fileName())) {
                continue;
            }
            for (int node = 1; node < file.nodeCount(); node++) {
                if (file.is(node, "AwaitExpression")) {
                    int operand = file.child(node, "expression");
                    if (operand != 0) {
                        sources.add(file);
                        operands.add(operand);
                    }
                }
            }
        }
        Map<String, List<Wrap>> marked = new LinkedHashMap<>();
        if (operands.isEmpty()) {
            return marked;
        }
        List<String> handles = new ArrayList<>();
        for (int i = 0; i < operands.size(); i++) {
            handles.add(sources.get(i).handle(operands.get(i)));
        }
        Map<String, Object> params = new LinkedHashMap<>(session);
        params.put("locations", handles);
        JsonNode types = client.request("getTypeAtLocations", params);
        List<Integer> asked = new ArrayList<>();
        List<TscApiClient.Request> requests = new ArrayList<>();
        for (int i = 0; i < operands.size(); i++) {
            JsonNode type = TscResponse.element(types, i);
            JsonNode id = type == null || !type.isObject() ? null : TscResponse.optional(type, "id");
            if (id != null && id.isNumber()) {
                Map<String, Object> request = new LinkedHashMap<>(session);
                request.put("type", id.getLongValue());
                request.put("flags", NO_TRUNCATION | IN_TYPE_ALIAS);
                // without the location, for which it is printed by the name the source imports it by
                requests.add(new TscApiClient.Request("typeToString", request));
                asked.add(i);
            }
        }
        List<JsonNode> printed = requests.isEmpty() ? List.of() : client.batch(requests);
        for (int k = 0; k < asked.size(); k++) {
            JsonNode text = printed.get(k);
            if (text.isString() && isSingle(text.getStringValue())) {
                int i = asked.get(k);
                TscSourceFile file = sources.get(i);
                int operand = operands.get(i);
                int start = JavaAnnotationDecorators.tokenStart(file.text(), file.pos(operand), file.end(operand));
                marked.computeIfAbsent(file.fileName(), ignored -> new ArrayList<>()).add(new Wrap(start, file.end(operand), FUNCTION + "(", ")", RANK));
            }
        }
        return marked;
    }

    // A printed type that is a publisher of one result, also in a union with null, by its name or by the module it is
    // declared in: import("micronaut").JavaSinglePublisher<Book>. One that holds such a publisher, as a promise of
    // one, is not.
    static boolean isSingle(@Nullable String printed) {
        if (printed == null) {
            return false;
        }
        for (String member : unionOf(printed)) {
            String type = member.strip();
            if (type.startsWith("import(")) {
                int named = type.indexOf(").");
                type = named < 0 ? type : type.substring(named + 2);
            }
            int arguments = type.indexOf('<');
            if (SINGLE_PUBLISHERS.contains(arguments < 0 ? type : type.substring(0, arguments))) {
                return true;
            }
        }
        return false;
    }

    // the members of a union, at the bars that are in no brackets
    private static List<String> unionOf(String printed) {
        List<String> members = new ArrayList<>();
        int depth = 0;
        int start = 0;
        for (int i = 0; i < printed.length(); i++) {
            char c = printed.charAt(i);
            if (c == '<' || c == '(' || c == '[' || c == '{') {
                depth++;
            } else if ((c == ')' || c == ']' || c == '}' || c == '>' && printed.charAt(i - 1) != '=') && depth > 0) {
                depth--;
            } else if (c == '|' && depth == 0) {
                members.add(printed.substring(start, i));
                start = i + 1;
            }
        }
        members.add(printed.substring(start));
        return members;
    }
}

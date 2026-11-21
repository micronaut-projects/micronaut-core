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
 * Marks each {@code await} of a value the declarations type as {@code JavaSinglePublisher}: a publisher of one result,
 * which a Java method that is {@code @SingleResult} returns, as {@code HttpClient.retrieve} does. Awaiting a publisher
 * that JavaScript cannot tell is of one result gives the publisher; the declarations promise the result. The operand
 * goes through a function of the run time, which makes a promise of the first item of a Java publisher, and hands
 * anything else back as it is: {@code await client.retrieve(url)} is emitted as
 * {@code await __micronautSingle(client.retrieve(url))} (BL116).
 *
 * <p>The checker says the type of each operand. The change is made to the copy of the sources the JavaScript is
 * emitted from, on the line of the {@code await}, so every line stays the line it was.</p>
 */
@Internal
final class SinglePublisherAwaits {

    /** The function of the run time an operand goes through. */
    static final String FUNCTION = "__micronautSingle";
    private static final String SINGLE_PUBLISHER = "JavaSinglePublisher";
    private static final int NO_TRUNCATION = 1;

    private SinglePublisherAwaits() {
    }

    /**
     * Marks the awaits of publishers of one result in the sources to emit.
     *
     * @param client The client of the compiler
     * @param session The snapshot and project the sources were checked in
     * @param parsed The sources as the compiler parsed them
     * @param files The files to emit JavaScript for
     * @param copies The text of a file where the copy already differs from the source, by the file
     * @return The text of every file that has such an await, with each marked, by the file
     */
    static Map<String, String> marked(TscApiClient client, Map<String, Object> session, List<TscSourceFile> parsed, Set<String> files,
                                      Map<String, String> copies) {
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
        Map<String, String> marked = new LinkedHashMap<>();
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
                request.put("flags", NO_TRUNCATION);
                request.put("location", handles.get(i));
                requests.add(new TscApiClient.Request("typeToString", request));
                asked.add(i);
            }
        }
        List<JsonNode> printed = requests.isEmpty() ? List.of() : client.batch(requests);
        Map<TscSourceFile, List<int[]>> ranges = new LinkedHashMap<>();
        for (int k = 0; k < asked.size(); k++) {
            JsonNode text = printed.get(k);
            if (text != null && text.isString() && isSingle(text.getStringValue())) {
                int i = asked.get(k);
                TscSourceFile file = sources.get(i);
                int operand = operands.get(i);
                int start = JavaAnnotationDecorators.tokenStart(file.text(), file.pos(operand), file.end(operand));
                ranges.computeIfAbsent(file, ignored -> new ArrayList<>()).add(new int[] {start, file.end(operand)});
            }
        }
        ranges.forEach((file, marks) -> marked.put(file.fileName(), mark(copies.getOrDefault(file.fileName(), file.text()), marks)));
        return marked;
    }

    // The text with each range wrapped in a call of the function. What goes in is put in from the end back, so that
    // every place still to come keeps its offset: an await inside the operand of another is wrapped too.
    private static String mark(String text, List<int[]> ranges) {
        List<int[]> insertions = new ArrayList<>();
        for (int[] range : ranges) {
            insertions.add(new int[] {range[1], 1});
            insertions.add(new int[] {range[0], 0});
        }
        // at one place, the call that opens is put in first, so that the one that closes ends up before it
        insertions.sort(Comparator.comparingInt((int[] insertion) -> insertion[0]).reversed().thenComparingInt(insertion -> insertion[1]));
        StringBuilder out = new StringBuilder(text);
        for (int[] insertion : insertions) {
            out.insert(insertion[0], insertion[1] == 1 ? ")" : FUNCTION + "(");
        }
        return out.toString();
    }

    // a printed type that is a publisher of one result, also inside a union with null
    static boolean isSingle(@Nullable String printed) {
        return printed != null && printed.contains(SINGLE_PUBLISHER);
    }
}

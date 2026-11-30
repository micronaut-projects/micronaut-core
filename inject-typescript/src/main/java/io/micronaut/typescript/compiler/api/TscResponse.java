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
package io.micronaut.typescript.compiler.api;

import io.micronaut.core.annotation.Internal;
import io.micronaut.core.annotation.Experimental;
import io.micronaut.json.tree.JsonNode;
import org.jspecify.annotations.Nullable;

/**
 * Reads the parts of a response the protocol always sends, failing with the request's context when one is missing.
 */
@Experimental
@Internal
public final class TscResponse {

    private TscResponse() {
    }

    /**
     * @param node An object of a response
     * @param name The name of a member
     * @return The member
     */
    public static JsonNode member(JsonNode node, String name) {
        JsonNode member = node.get(name);
        if (member == null || member.isNull()) {
            throw new TscApiException(null, "The response has no [" + name + "]: " + node, null);
        }
        return member;
    }

    /**
     * @param node An object of a response
     * @param name The name of a member
     * @return The member, or null if the response leaves it out
     */
    public static @Nullable JsonNode optional(JsonNode node, String name) {
        JsonNode member = node.get(name);
        return member == null || member.isNull() ? null : member;
    }

    /**
     * @param node An array of a response
     * @param index The index of an element
     * @return The element, or null if the response has JSON null there
     */
    public static @Nullable JsonNode element(JsonNode node, int index) {
        JsonNode element = node.get(index);
        return element == null || element.isNull() ? null : element;
    }

    /**
     * @param node A value of a response
     * @return The value as maps, lists, strings, numbers and booleans, as a request takes it back
     */
    public static Object value(JsonNode node) {
        Object value = node.getValue();
        if (value == null) {
            throw new TscApiException(null, "The response has no value", null);
        }
        return value;
    }
}

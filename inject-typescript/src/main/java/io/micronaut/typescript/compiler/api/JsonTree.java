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
import io.micronaut.jackson.core.tree.JsonNodeTreeCodec;
import io.micronaut.json.tree.JsonNode;
import org.jspecify.annotations.Nullable;
import tools.jackson.core.JacksonException;
import tools.jackson.core.JsonParser;
import tools.jackson.core.ObjectReadContext;
import tools.jackson.core.json.JsonFactory;

import java.io.IOException;

/**
 * Reads the JSON of the build: what the compiler answers, the descriptions of npm packages and the model file. The
 * tool runs with the class path of the project it compiles, where a {@code JsonMapper} is one of the beans of the
 * application, which the tool must not start. So it reads the tree itself, without a mapper.
 */
@Internal
public final class JsonTree {

    private static final JsonFactory FACTORY = new JsonFactory();

    private JsonTree() {
    }

    /**
     * @param json The JSON, in UTF-8
     * @return What it holds, or {@code null} if it is empty
     * @throws IOException If it is not JSON
     */
    public static @Nullable JsonNode read(byte[] json) throws IOException {
        try (JsonParser parser = FACTORY.createParser(ObjectReadContext.empty(), json)) {
            return parser.nextToken() == null ? null : JsonNodeTreeCodec.getInstance().readTree(parser);
        } catch (JacksonException e) {
            // Jackson declares none of its own
            throw new IOException(e.getMessage(), e);
        }
    }
}

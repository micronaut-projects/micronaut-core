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
package io.micronaut.context.python;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.InputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * The generated configuration schema must accept the GraalPy option tables that work at runtime.
 */
final class GraalPyConfigurationSchemaTest {

    @Test
    void engineOptionsAreAnObjectLikeTheContextOptions() throws IOException {
        // graalpy.engine.options is set through Engine.Builder#options(Map), a @ConfigurationBuilder method
        JsonNode engine = schema("io.micronaut.context.python.GraalPyEngineFactory$GraalPyEngineConfiguration");

        assertEquals("object", engine.at("/properties/options/type").asString(), engine.toString());
        // its option names contain dots, as engine.CompilerThreads does, so each must be accepted as a string value
        assertEquals("string", engine.at("/properties/options/additionalProperties/type").asString(), engine.toString());
    }

    private static JsonNode schema(String configurationClass) throws IOException {
        String resource = "META-INF/micronaut-configuration-schemas/" + configurationClass + ".json";
        try (InputStream input = GraalPyConfigurationSchemaTest.class.getClassLoader().getResourceAsStream(resource)) {
            assertNotNull(input, resource);
            return JsonMapper.builder().build().readTree(input);
        }
    }
}

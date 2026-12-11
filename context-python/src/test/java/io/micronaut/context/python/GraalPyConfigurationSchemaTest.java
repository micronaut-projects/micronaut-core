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

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The generated configuration schema must accept the GraalPy option tables that work at runtime.
 */
final class GraalPyConfigurationSchemaTest {

    @Test
    void engineOptionsAreAnObjectLikeTheContextOptions() throws IOException {
        // graalpy.engine.options is set through Engine.Builder#options(Map), a @ConfigurationBuilder method
        String engine = schema("io.micronaut.context.python.GraalPyEngineFactory$GraalPyEngineConfiguration");

        assertTrue(engine.contains("\"options\":{\"type\":\"object\""), engine);
    }

    private static String schema(String configurationClass) throws IOException {
        String resource = "META-INF/micronaut-configuration-schemas/" + configurationClass + ".json";
        try (InputStream input = GraalPyConfigurationSchemaTest.class.getClassLoader().getResourceAsStream(resource)) {
            assertNotNull(input, resource);
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}

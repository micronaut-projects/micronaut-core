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
package io.micronaut.http.server.tck.tests.codec;

import io.micronaut.core.type.Argument;
import io.micronaut.http.tck.ServerUnderTest;
import io.micronaut.http.tck.ServerUnderTestProviderUtils;
import io.micronaut.json.JsonMapper;
import io.micronaut.json.JsonReadOptions;
import io.micronaut.json.JsonReadOptions.CoercionMode;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.function.Executable;

import java.io.IOException;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The JSON mapper provided by the server must support stricter reads without changing
 * the settings used for other requests.
 */
@SuppressWarnings("java:S5960")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
public final class JsonMapperReadOptionsTest {
    private ServerUnderTest server;
    private JsonMapper original;

    @BeforeAll
    void start() {
        server = ServerUnderTestProviderUtils.getServerUnderTestProvider().getServer("JsonMapperReadOptionsTest");
        original = server.getApplicationContext().getBean(JsonMapper.class);
    }

    @AfterAll
    void stop() throws IOException {
        server.close();
    }

    @Test
    void countsOpenContainersAndPreservesTighterLimits() throws IOException {
        JsonMapper limited = original.cloneWithReadOptions(new JsonReadOptions(2, CoercionMode.DEFAULT, false, false));
        JsonMapper strict = limited.cloneWithReadOptions(JsonReadOptions.strict(64));
        for (JsonMapper mapper : List.of(limited, strict)) {
            assertEquals(Map.of("a", List.of("b")), mapper.readValue("{\"a\":[\"b\"]}", Object.class));
            assertRejected(() -> mapper.readValue("{\"a\":[{}]}", Object.class));
        }
        assertEquals(Map.of("a", List.of(Map.of())), original.readValue("{\"a\":[{}]}", Object.class));
    }

    @Test
    void strictSyntaxRejectsExtensions() throws IOException {
        JsonMapper mapper = original.cloneWithReadOptions(new JsonReadOptions(8, CoercionMode.DEFAULT, true, false));
        assertEquals(List.of("a"), mapper.readValue("[\"a\"]", Object.class));
        assertRejected(() -> mapper.readValue("[/* comment */\"a\"]", Object.class));
        assertRejected(() -> mapper.readValue("[\"a\",]", Object.class));
    }

    @Test
    void requiresOneRootValue() throws IOException {
        JsonMapper mapper = original.cloneWithReadOptions(new JsonReadOptions(8, CoercionMode.DEFAULT, false, true));
        assertEquals(Map.of(), mapper.readValue("{} \r\n", Object.class));
        assertRejected(() -> mapper.readValue("{} {}", Object.class));
        assertRejected(() -> mapper.readValue("{} trailing", Object.class));
    }

    @Test
    void strictCoercionRejectsWrappingAndUnwrappingSingleValues() throws IOException {
        JsonMapper mapper = original.cloneWithReadOptions(new JsonReadOptions(8, CoercionMode.STRICT, false, false));
        Argument<List<String>> strings = Argument.listOf(String.class);
        assertEquals(List.of("a"), mapper.readValue("[\"a\"]", strings));
        assertEquals("a", mapper.readValue("\"a\"", String.class));
        assertRejected(() -> mapper.readValue("[\"a\"]", String.class));
        assertRejected(() -> mapper.readValue("\"a\"", strings));
    }

    @Test
    void strictReadsPreserveScalarTypes() throws IOException {
        JsonMapper mapper = original.cloneWithReadOptions(JsonReadOptions.strict(8));
        assertEquals("1", mapper.readValue("\"1\"", String.class));
        assertEquals(1, mapper.readValue("1", Integer.class));
        assertTrue(mapper.readValue("true", Boolean.class));
        assertEquals(1.5, mapper.readValue("1.5", Double.class));
        assertRejected(() -> mapper.readValue("1", String.class));
        assertRejected(() -> mapper.readValue("true", String.class));
        assertRejected(() -> mapper.readValue("\"1\"", Integer.class));
        assertRejected(() -> mapper.readValue("1.5", Integer.class));
        assertRejected(() -> mapper.readValue("1", Boolean.class));
        assertRejected(() -> mapper.readValue("\"NaN\"", Double.class));
    }

    private static void assertRejected(Executable read) {
        // Mappers report invalid input with different checked and unchecked exceptions.
        Exception failure = assertThrows(Exception.class, read);
        assertFalse(failure instanceof UnsupportedOperationException, failure::toString);
    }
}

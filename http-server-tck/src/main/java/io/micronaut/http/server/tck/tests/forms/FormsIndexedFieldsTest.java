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
package io.micronaut.http.server.tck.tests.forms;

import io.micronaut.context.annotation.Requires;
import io.micronaut.core.annotation.Introspected;
import io.micronaut.core.annotation.ReflectiveAccess;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.MediaType;
import io.micronaut.http.annotation.Body;
import io.micronaut.http.annotation.Consumes;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Post;
import io.micronaut.http.annotation.Produces;
import io.micronaut.http.tck.AssertionUtils;
import io.micronaut.http.tck.HttpResponseAssertion;
import io.micronaut.http.tck.TestScenario;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;

@SuppressWarnings({
    "java:S5960", // We're allowed assertions, as these are used in tests only
    "checkstyle:MissingJavadocType",
    "checkstyle:DesignForExtension"
})
public class FormsIndexedFieldsTest {
    private static final String SPEC_NAME = "FormsIndexedFieldsTest";

    @Test
    public void mapWithNumericKeys() throws IOException {
        assertForm(fields("messages[0]", "Hello world", "messages[1]", "Hola todos"),
            "messages={0=Hello world, 1=Hola todos} tags=null");
    }

    @Test
    public void mapWithTextKeys() throws IOException {
        assertForm(fields("messages[en]", "Hello world", "messages[es]", "Hola todos"),
            "messages={en=Hello world, es=Hola todos} tags=null");
    }

    @Test
    public void mapKeysAreKeptAsSent() throws IOException {
        assertForm(fields("messages[en-US]", "Hello", "messages[enUS]", "Hi"),
            "messages={en-US=Hello, enUS=Hi} tags=null");
    }

    @Test
    public void list() throws IOException {
        assertForm(fields("tags[1]", "b", "tags[0]", "a"),
            "messages=null tags=[a, b]");
    }

    @Test
    public void mapAndList() throws IOException {
        assertForm(fields("messages[0]", "Hello world", "tags[0]", "a"),
            "messages={0=Hello world} tags=[a]");
    }

    private static Map<String, String> fields(String... namesAndValues) {
        Map<String, String> fields = new LinkedHashMap<>();
        for (int i = 0; i < namesAndValues.length; i += 2) {
            fields.put(namesAndValues[i], namesAndValues[i + 1]);
        }
        return fields;
    }

    private static void assertForm(Map<String, String> fields, String expected) throws IOException {
        String urlEncoded = fields.entrySet().stream()
            .map(e -> URLEncoder.encode(e.getKey(), StandardCharsets.UTF_8) + '=' + URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8))
            .collect(Collectors.joining("&"));
        assertRequest(HttpRequest.POST("/forms/indexed", urlEncoded).contentType(MediaType.APPLICATION_FORM_URLENCODED_TYPE), expected);

        // written by hand, as not every client can write a MultipartBody
        String boundary = "indexed-fields";
        String multipart = fields.entrySet().stream()
            .map(e -> "--" + boundary + "\r\nContent-Disposition: form-data; name=\"" + e.getKey() + "\"\r\n\r\n" + e.getValue() + "\r\n")
            .collect(Collectors.joining("", "", "--" + boundary + "--\r\n"));
        assertRequest(HttpRequest.POST("/forms/indexed", multipart)
            .contentType(MediaType.of(MediaType.MULTIPART_FORM_DATA + "; boundary=" + boundary)), expected);
    }

    private static void assertRequest(HttpRequest<?> request, String expected) throws IOException {
        TestScenario.builder()
            .specName(SPEC_NAME)
            .request(request)
            .assertion((server, req) ->
                AssertionUtils.assertDoesNotThrow(server, req, HttpResponseAssertion.builder()
                    .status(HttpStatus.OK)
                    .body(expected)
                    .build()))
            .run();
    }

    @Controller("/forms")
    @Requires(property = "spec.name", value = SPEC_NAME)
    public static class IndexedFieldsController {
        @Consumes({MediaType.APPLICATION_FORM_URLENCODED, MediaType.MULTIPART_FORM_DATA})
        @Produces(MediaType.TEXT_PLAIN)
        @Post("/indexed")
        String indexed(@Body IndexedFields form) {
            return "messages=" + (form.messages() == null ? null : new TreeMap<>(form.messages())) + " tags=" + form.tags();
        }
    }

    @Introspected
    @ReflectiveAccess
    public record IndexedFields(@Nullable Map<String, String> messages,
                                @Nullable List<String> tags) {
    }
}

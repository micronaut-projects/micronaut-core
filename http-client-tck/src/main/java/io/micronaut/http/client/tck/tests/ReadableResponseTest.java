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
package io.micronaut.http.client.tck.tests;

import io.micronaut.context.annotation.Requires;
import io.micronaut.core.io.Readable;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.MediaType;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Get;
import io.micronaut.http.annotation.QueryValue;
import io.micronaut.http.client.HttpClient;
import io.micronaut.http.tck.ServerUnderTest;
import io.micronaut.http.tck.ServerUnderTestProviderUtils;
import io.micronaut.http.uri.UriBuilder;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.io.Reader;
import java.io.StringWriter;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Collections;

import static org.junit.jupiter.api.Assertions.assertEquals;

@SuppressWarnings({
    "java:S5960", // We're allowed assertions, as these are used in tests only
    "checkstyle:MissingJavadocType",
    "checkstyle:DesignForExtension"
})
class ReadableResponseTest {

    private static final String SPEC_NAME = "ReadableResponseTest";
    /**
     * A body that is also the name of a resource, which the client must not open.
     */
    private static final String BODY = "classpath:io/micronaut/http/HttpRequest.class é";

    @ParameterizedTest
    @ValueSource(strings = {
        MediaType.TEXT_PLAIN,
        MediaType.TEXT_PLAIN + ";charset=ISO-8859-1",
        MediaType.TEXT_PLAIN + ";charset=unknown",
        MediaType.TEXT_HTML,
        MediaType.APPLICATION_JSON,
        MediaType.APPLICATION_OCTET_STREAM
    })
    void aReadableResponseIsTheBody(String contentType) throws IOException {
        try (ServerUnderTest server = ServerUnderTestProviderUtils.getServerUnderTestProvider().getServer(SPEC_NAME, Collections.emptyMap());
             HttpClient client = server.getApplicationContext().createBean(HttpClient.class, server.getURL().orElseThrow())) {
            Readable readable = client.toBlocking().retrieve(
                HttpRequest.GET(UriBuilder.of("/readable-response").queryParam("type", contentType).build()),
                Readable.class);
            StringWriter text = new StringWriter();
            try (Reader reader = readable.asReader()) {
                reader.transferTo(text);
            }
            assertEquals(BODY, text.toString());
        }
    }

    @Controller("/readable-response")
    @Requires(property = "spec.name", value = SPEC_NAME)
    static class ReadableResponseController {

        @Get
        HttpResponse<byte[]> get(@QueryValue String type) {
            MediaType mediaType = MediaType.of(type);
            Charset charset = type.contains("ISO-8859-1") ? StandardCharsets.ISO_8859_1 : StandardCharsets.UTF_8;
            return HttpResponse.ok(BODY.getBytes(charset))
                .contentType(mediaType);
        }
    }
}

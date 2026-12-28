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
import io.micronaut.core.annotation.Introspected;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.MediaType;
import io.micronaut.http.annotation.Body;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Get;
import io.micronaut.http.annotation.Post;
import io.micronaut.http.client.annotation.Client;
import io.micronaut.http.tck.ServerUnderTest;
import io.micronaut.http.tck.ServerUnderTestProviderUtils;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The server and a declarative client read and write a vendor JSON type that is listed in
 * {@code micronaut.codec.json.additional-types}.
 */
@SuppressWarnings({
    "java:S5960", // We're allowed assertions, as these are used in tests only
    "checkstyle:MissingJavadocType",
    "checkstyle:DesignForExtension"
})
public class JsonAdditionalTypesTest {
    public static final String SPEC_NAME = "JsonAdditionalTypesTest";
    public static final String VENDOR_JSON = "application/vnd.acme+json";

    @Test
    void vendorJsonTypeIsWritten() throws IOException {
        try (ServerUnderTest server = server()) {
            HttpResponse<Widget> response = server.getApplicationContext().getBean(WidgetClient.class).get();

            assertEquals(VENDOR_JSON, response.getContentType().map(MediaType::getName).orElse(null));
            assertEquals(new Widget("widget", 3), response.body());
        }
    }

    @Test
    void vendorJsonTypeIsRead() throws IOException {
        try (ServerUnderTest server = server()) {
            Widget response = server.getApplicationContext().getBean(WidgetClient.class).post(new Widget("posted", 7));

            assertEquals(new Widget("posted-echo", 8), response);
        }
    }

    private static ServerUnderTest server() {
        return ServerUnderTestProviderUtils.getServerUnderTestProvider().getServer(
            SPEC_NAME,
            Map.of("micronaut.codec.json.additional-types", List.of(VENDOR_JSON))
        );
    }

    @Requires(property = "spec.name", value = SPEC_NAME)
    @Controller("/json-additional-types")
    static class WidgetController {

        @Get(produces = VENDOR_JSON)
        Widget get() {
            return new Widget("widget", 3);
        }

        @Post(consumes = VENDOR_JSON, produces = VENDOR_JSON)
        Widget post(@Body Widget widget) {
            return new Widget(widget.name() + "-echo", widget.count() + 1);
        }
    }

    @Requires(property = "spec.name", value = SPEC_NAME)
    @Client("/json-additional-types")
    interface WidgetClient {

        @Get(consumes = VENDOR_JSON)
        HttpResponse<Widget> get();

        @Post(produces = VENDOR_JSON, consumes = VENDOR_JSON)
        Widget post(@Body Widget widget);
    }

    @Introspected
    record Widget(String name, int count) {
    }
}

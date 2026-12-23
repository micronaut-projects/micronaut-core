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
package io.micronaut.http.server.netty.multipart;

import io.micronaut.context.ApplicationContext;
import io.micronaut.context.annotation.Requires;
import io.micronaut.http.MediaType;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Part;
import io.micronaut.http.annotation.Post;
import io.micronaut.http.multipart.PartData;
import io.micronaut.runtime.server.EmbeddedServer;
import org.junit.jupiter.api.Test;
import org.reactivestreams.Publisher;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

class NestedMultipartPublisherTest {
    private static final String SPEC_NAME = "NestedMultipartPublisherTest";

    // https://github.com/micronaut-projects/micronaut-core/issues/14833
    @Test
    void bindsFileChunksToNestedPublishers() throws Exception {
        String body = "--upload-boundary\r\n"
            + "Content-Disposition: form-data; name=\"files\"; filename=\"data.txt\"\r\n"
            + "Content-Type: text/plain\r\n\r\n"
            + "abc\r\n"
            + "--upload-boundary--\r\n";

        try (ApplicationContext context = ApplicationContext.run(Map.of("spec.name", SPEC_NAME));
             EmbeddedServer server = context.getBean(EmbeddedServer.class).start();
             HttpClient client = HttpClient.newHttpClient()) {
            HttpRequest request = HttpRequest.newBuilder(server.getURI().resolve("/nested-part-data"))
                .header("Content-Type", "multipart/form-data; boundary=upload-boundary")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
            assertEquals(200, response.statusCode(), response.body());
            assertEquals("3", response.body());
        }
    }

    @Controller("/nested-part-data")
    @Requires(property = "spec.name", value = SPEC_NAME)
    static class UploadController {
        @Post(consumes = MediaType.MULTIPART_FORM_DATA, produces = MediaType.TEXT_PLAIN)
        Mono<String> upload(@Part("files") Publisher<Publisher<PartData>> files) {
            return Flux.from(files)
                .concatMap(Flux::from)
                .map(chunk -> {
                    try (chunk) {
                        return chunk.getBytes().length;
                    }
                })
                .reduce(0, Integer::sum)
                .map(String::valueOf);
        }
    }
}

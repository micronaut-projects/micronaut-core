package io.micronaut.http.server.netty.multipart;

import io.micronaut.context.ApplicationContext;
import io.micronaut.context.annotation.Requires;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.MediaType;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Part;
import io.micronaut.http.annotation.Post;
import io.micronaut.http.client.HttpClient;
import io.micronaut.http.client.multipart.MultipartBody;
import io.micronaut.http.multipart.PartData;
import io.micronaut.runtime.server.EmbeddedServer;
import org.junit.jupiter.api.Test;
import org.reactivestreams.Publisher;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.nio.charset.StandardCharsets;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * A {@code Publisher<Publisher<PartData>>} argument receives the chunks of each uploaded file.
 */
class NestedPartDataPublisherTest {
    private static final String SPEC_NAME = "NestedPartDataPublisherTest";

    @Test
    void chunksOfEachFileAreBound() {
        try (EmbeddedServer server = ApplicationContext.run(EmbeddedServer.class, Map.of("spec.name", SPEC_NAME));
             HttpClient client = server.getApplicationContext().createBean(HttpClient.class, server.getURL())) {
            MultipartBody body = MultipartBody.builder()
                .addPart("files", "a.txt", MediaType.TEXT_PLAIN_TYPE, "hello".getBytes(StandardCharsets.UTF_8))
                .addPart("files", "b.json", MediaType.APPLICATION_JSON_TYPE, "[1]".getBytes(StandardCharsets.UTF_8))
                .build();

            String response = client.toBlocking().retrieve(HttpRequest.POST("/nested-part-data", body)
                .contentType(MediaType.MULTIPART_FORM_DATA_TYPE)
                .accept(MediaType.TEXT_PLAIN_TYPE));

            assertEquals("a.txt text/plain hello, b.json application/json [1]", response);
        }
    }

    @Controller("/nested-part-data")
    @Requires(property = "spec.name", value = SPEC_NAME)
    static class Route {
        @Post(consumes = MediaType.MULTIPART_FORM_DATA, produces = MediaType.TEXT_PLAIN)
        Mono<String> upload(@Part("files") Publisher<Publisher<PartData>> files) {
            return Flux.from(files)
                .concatMap(file -> Flux.from(file)
                    .map(Route::describe)
                    .reduce((first, next) -> first + next.substring(next.lastIndexOf(' ') + 1)))
                .collectList()
                .map(parts -> String.join(", ", parts));
        }

        private static String describe(PartData data) {
            return data.fieldMetadata().fileName() + " " + data.getContentType().map(MediaType::getName).orElse(null)
                + " " + new String(data.getBytes(), StandardCharsets.UTF_8);
        }
    }
}

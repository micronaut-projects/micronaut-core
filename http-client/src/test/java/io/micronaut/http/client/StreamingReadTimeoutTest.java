package io.micronaut.http.client;

import io.micronaut.context.ApplicationContext;
import io.micronaut.context.annotation.Requires;
import io.micronaut.http.MediaType;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Get;
import io.micronaut.http.annotation.QueryValue;
import io.micronaut.http.client.annotation.Client;
import io.micronaut.http.client.exceptions.ReadTimeoutException;
import io.micronaut.runtime.server.EmbeddedServer;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import reactor.core.publisher.Flux;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

/**
 * The read timeout of the client applies between the reads of a streamed response, and not to the
 * response as a whole. The read idle timeout is for WebSockets and does not apply.
 */
class StreamingReadTimeoutTest {

    @ParameterizedTest
    @ValueSource(ints = {1, 2})
    void aStreamCanTakeLongerThanTheTimeouts(int version) {
        try (ApplicationContext ctx = start(version, "1s", "500ms");
             EmbeddedServer ignored = ctx.getBean(EmbeddedServer.class).start()) {
            StreamClient client = ctx.getBean(StreamClient.class);
            List<Integer> expected = IntStream.range(0, 25).boxed().toList();
            // 25 items, 100ms apart: longer than both timeouts, but never quiet for that long
            Assertions.assertEquals(expected, client.json(25, 100).map(Item::index).collectList().block());
            Assertions.assertEquals(expected, client.events(25, 100).map(Item::index).collectList().block());
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 2})
    void aQuietStreamFailsAfterTheReadTimeout(int version) {
        try (ApplicationContext ctx = start(version, "500ms", "1m");
             EmbeddedServer ignored = ctx.getBean(EmbeddedServer.class).start()) {
            StreamClient client = ctx.getBean(StreamClient.class);
            ReadTimeoutException json = Assertions.assertThrows(ReadTimeoutException.class, () -> client.json(2, 3000).collectList().block());
            Assertions.assertTrue(json.isHeadersReceived());
            ReadTimeoutException events = Assertions.assertThrows(ReadTimeoutException.class, () -> client.events(2, 3000).collectList().block());
            Assertions.assertTrue(events.isHeadersReceived());
            // the failure names the client, like the other failures of an event stream
            Assertions.assertEquals("/streaming-read-timeout", events.getServiceId());
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 2})
    void aLongerReadTimeoutAllowsAQuietStream(int version) {
        try (ApplicationContext ctx = start(version, "30s", "200ms");
             EmbeddedServer ignored = ctx.getBean(EmbeddedServer.class).start()) {
            StreamClient client = ctx.getBean(StreamClient.class);
            Assertions.assertEquals(2, client.json(2, 1000).collectList().block().size());
            Assertions.assertEquals(2, client.events(2, 1000).collectList().block().size());
        }
    }

    private static ApplicationContext start(int version, String readTimeout, String readIdleTimeout) {
        boolean ssl = version == 2;
        return ApplicationContext.run(Map.ofEntries(
            Map.entry("spec.name", "StreamingReadTimeoutTest"),
            Map.entry("micronaut.server.port", -1),
            Map.entry("micronaut.server.http-version", ssl ? "2.0" : "1.1"),
            Map.entry("micronaut.server.ssl.enabled", ssl),
            Map.entry("micronaut.server.ssl.build-self-signed", true),
            Map.entry("micronaut.server.ssl.port", -1),
            Map.entry("micronaut.http.client.ssl.insecure-trust-all-certificates", ssl),
            Map.entry("micronaut.http.client.alpn-modes", ssl ? "h2" : "http/1.1"),
            Map.entry("micronaut.http.client.read-timeout", readTimeout),
            Map.entry("micronaut.http.client.read-idle-timeout", readIdleTimeout)
        ));
    }

    record Item(int index) {
    }

    @Requires(property = "spec.name", value = "StreamingReadTimeoutTest")
    @Client("/streaming-read-timeout")
    interface StreamClient {
        @Get(value = "/json", consumes = MediaType.APPLICATION_JSON_STREAM)
        Flux<Item> json(@QueryValue int count, @QueryValue long interval);

        @Get(value = "/events", consumes = MediaType.TEXT_EVENT_STREAM)
        Flux<Item> events(@QueryValue int count, @QueryValue long interval);
    }

    @Requires(property = "spec.name", value = "StreamingReadTimeoutTest")
    @Controller("/streaming-read-timeout")
    static class StreamController {
        @Get(value = "/json", produces = MediaType.APPLICATION_JSON_STREAM)
        Flux<Item> json(@QueryValue int count, @QueryValue long interval) {
            return items(count, interval);
        }

        @Get(value = "/events", produces = MediaType.TEXT_EVENT_STREAM)
        Flux<Item> events(@QueryValue int count, @QueryValue long interval) {
            return items(count, interval);
        }

        private static Flux<Item> items(int count, long interval) {
            // the first item is sent at once
            return Flux.interval(Duration.ZERO, Duration.ofMillis(interval)).onBackpressureBuffer().take(count).map(i -> new Item(i.intValue()));
        }
    }
}

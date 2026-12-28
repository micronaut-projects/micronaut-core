package io.micronaut.context.python;

import io.micronaut.context.ApplicationContext;
import io.micronaut.context.annotation.Requires;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.MediaType;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Get;
import io.micronaut.http.client.HttpClient;
import io.micronaut.runtime.server.EmbeddedServer;
import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.Value;
import org.junit.jupiter.api.Test;
import org.reactivestreams.Publisher;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CompletionStage;

import static io.micronaut.context.python.PythonContextRuntime.PYTHON;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Python coroutines and async generators served over HTTP/2 run on the Netty event loop of the
 * connection, as they do over HTTP/1: the default HTTP/2 pipelines (ALPN and h2c) have no Micronaut
 * inbound handler, so the loop is bound around the connection's own handlers.
 */
final class NettyPythonHttp2ServerTest {
    private static final String SPEC = "NettyPythonHttp2ServerTest";

    @Test
    void coroutinesAndGeneratorsRunOnTheEventLoopOverH2cPriorKnowledge() {
        Map<String, Object> properties = new HashMap<>();
        properties.put("micronaut.server.http-version", "2.0");
        properties.put("micronaut.http.client.plaintext-mode", "h2c_prior_knowledge");
        assertServedOnTheEventLoop(properties);
    }

    @Test
    void coroutinesAndGeneratorsRunOnTheEventLoopOverAlpn() {
        Map<String, Object> properties = new HashMap<>();
        properties.put("micronaut.server.http-version", "2.0");
        properties.put("micronaut.server.ssl.enabled", true);
        properties.put("micronaut.server.ssl.build-self-signed", true);
        properties.put("micronaut.server.ssl.port", -1);
        properties.put("micronaut.http.client.ssl.insecure-trust-all-certificates", true);
        properties.put("micronaut.http.client.alpn-modes", "h2");
        assertServedOnTheEventLoop(properties);
    }

    @Test
    void coroutinesAndGeneratorsRunOnTheEventLoopOverHttp1() {
        assertServedOnTheEventLoop(new HashMap<>());
    }

    private static void assertServedOnTheEventLoop(Map<String, Object> properties) {
        properties.put("spec.name", SPEC);
        properties.put("micronaut.python.pool.enabled", true);
        properties.put("micronaut.python.pool.size", 1);
        try (EmbeddedServer server = ApplicationContext.run(EmbeddedServer.class, properties);
             HttpClient client = server.getApplicationContext().createBean(HttpClient.class, server.getURL())) {
            String expectedVersion = properties.containsKey("micronaut.server.http-version") ? "HTTP_2_0" : "HTTP_1_1";
            // the first request of a connection too: over ALPN it arrives with the end of the TLS handshake
            for (int i = 0; i < 3; i++) {
                String[] coroutine = client.toBlocking().retrieve(HttpRequest.GET("/python-loop/coroutine"), String.class).split("\\|");
                assertEquals(expectedVersion, coroutine[0]);
                // without a bound loop the coroutine is offloaded to the blocking executor
                assertEquals(coroutine[1], coroutine[2], "the coroutine left the event loop of the request");
            }
            // without a bound loop an async generator cannot be streamed at all
            assertEquals("0|1|2|", client.toBlocking().retrieve(HttpRequest.GET("/python-loop/generator"), String.class));
        }
    }

    @Controller("/python-loop")
    @Requires(property = "spec.name", value = SPEC)
    static final class PythonLoopController {
        private final Value functions;

        PythonLoopController(Context context) {
            this.functions = context.eval(PYTHON, """
                import asyncio
                import java
                Thread = java.type("java.lang.Thread")
                async def coroutine():
                    await asyncio.sleep(0)
                    return Thread.currentThread().getName()
                async def generator():
                    for i in range(3):
                        await asyncio.sleep(0)
                        yield str(i) + "|"
                {"coroutine": coroutine, "generator": generator}
                """);
        }

        @Get(value = "/coroutine", produces = MediaType.TEXT_PLAIN)
        @SuppressWarnings("unchecked")
        CompletionStage<String> coroutine(HttpRequest<?> request) {
            String requestThread = request.getHttpVersion() + "|" + Thread.currentThread().getName();
            CompletionStage<Object> stage = PythonAsyncioRuntime.toCompletionStage(functions.getHashValue("coroutine").execute());
            return stage.thenApply(pythonThread -> requestThread + "|" + pythonThread);
        }

        @Get(value = "/generator", produces = MediaType.TEXT_PLAIN)
        @SuppressWarnings("unchecked")
        Publisher<String> generator() {
            return PythonAsyncioRuntime.generatorToPublisher(functions.getHashValue("generator").execute());
        }
    }
}

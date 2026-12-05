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
package io.micronaut.context.typescript;

import io.micronaut.context.ApplicationContext;
import io.micronaut.context.typescript.JsRuntimeSpikeTest.Book;
import io.micronaut.context.typescript.JsRuntimeSpikeTest.BookControllerStub;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Get;
import io.micronaut.http.netty.channel.EventLoopGroupRegistry;
import io.micronaut.runtime.server.EmbeddedServer;
import io.netty.channel.EventLoop;
import io.netty.util.concurrent.EventExecutor;
import org.graalvm.polyglot.Engine;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The performance gate of spike S2: the same route served by the Micronaut Netty server from Java and from
 * TypeScript, under the same load. The TypeScript route calls the emitted module through a stub on the event loop
 * that read the request, in that loop's own JavaScript context.
 *
 * <p>Needs {@code wrk} on the PATH and {@code -Pmicronaut.typescript.http-benchmark}.</p>
 */
@EnabledIfSystemProperty(named = "micronaut.typescript.http-benchmark", matches = "true")
class HttpThroughputSpikeTest {

    /** The stub of the event loop a request is served on. */
    static final ThreadLocal<BookControllerStub> CONTROLLER = new ThreadLocal<>();

    @Test
    void servesTheSameRouteFromJavaAndFromTypeScript() throws Exception {
        // With one event loop the server is the bottleneck; with four the load generator on the same machine is
        for (int serverLoops : new int[] {1, 4}) {
            measure(serverLoops);
        }
    }

    private static void measure(int serverLoops) throws Exception {
        try (Engine engine = Engine.newBuilder("js").option("engine.WarnInterpreterOnly", "false").build();
             ApplicationContext context = ApplicationContext.run(Map.of(
                 "micronaut.server.port", -1,
                 "micronaut.netty.event-loops.default.num-threads", serverLoops))) {
            EmbeddedServer server = context.getBean(EmbeddedServer.class);
            server.start();

            // One JavaScript context for each event loop of the server
            JsModuleFileSystem modules = JsRuntimeSpikeTest.modules();
            List<JsEventLoop> loops = new ArrayList<>();
            for (EventExecutor executor : context.getBean(EventLoopGroupRegistry.class).getDefaultEventLoopGroup()) {
                JsEventLoop loop = JsEventLoop.create(engine, (EventLoop) executor, modules);
                loop.submit(() -> {
                    CONTROLLER.set(BookControllerStub.create(loop, id -> CompletableFuture.completedFuture(new Book("Dune", 612))));
                    return true;
                }).get();
                loops.add(loop);
            }
            assertEquals(serverLoops, loops.size());

            String java = "http://localhost:" + server.getPort() + "/java/7/title";
            String typescript = "http://localhost:" + server.getPort() + "/typescript/7/title";
            String label = engine.getImplementationName() + ", " + serverLoops + " server loop(s)";
            // warm both routes up, then alternate the measurements so that neither route gets the quieter machine
            wrk(java, 8);
            wrk(typescript, 12);
            for (int round = 1; round <= 3; round++) {
                System.out.printf("http %s, round %d, java:       %s%n", label, round, wrk(java, 8));
                System.out.printf("http %s, round %d, typescript: %s%n", label, round, wrk(typescript, 8));
            }
            for (JsEventLoop loop : loops) {
                loop.close();
            }
        }
    }

    private static String wrk(String url, int seconds) throws IOException, InterruptedException {
        Process process = new ProcessBuilder("wrk", "-t4", "-c128", "-d" + seconds + "s", "--latency", url).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        process.waitFor();
        return find(output, "Requests/sec:\\s+([\\d.]+)") + " requests/s, p50 " + find(output, "50%\\s+(\\S+)") + ", p99 " + find(output, "99%\\s+(\\S+)")
            + ", errors " + (output.contains("Non-2xx") ? find(output, "Non-2xx or 3xx responses: (\\d+)") : "0");
    }

    private static String find(String text, String pattern) {
        Matcher matcher = Pattern.compile(pattern).matcher(text);
        return matcher.find() ? matcher.group(1) : "?";
    }

    @Controller("/java")
    static class JavaBooksController {
        @Get("/{id}/title")
        CompletableFuture<String> title(int id) {
            return CompletableFuture.completedFuture(new Book("Dune", 612)).thenApply(book -> book.title().toUpperCase());
        }
    }

    @Controller("/typescript")
    static class TypeScriptBooksController {
        @Get("/{id}/title")
        CompletableFuture<String> title(int id) {
            return CONTROLLER.get().title(id);
        }
    }
}

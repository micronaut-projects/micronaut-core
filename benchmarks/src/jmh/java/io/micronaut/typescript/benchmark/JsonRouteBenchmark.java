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
package io.micronaut.typescript.benchmark;

import io.micronaut.context.ApplicationContext;
import io.micronaut.http.netty.channel.EventLoopGroupRegistry;
import io.micronaut.http.server.netty.NettyHttpServer;
import io.micronaut.runtime.server.EmbeddedServer;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.CompositeByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.http.DefaultFullHttpRequest;
import io.netty.handler.codec.http.FullHttpRequest;
import io.netty.handler.codec.http.FullHttpResponse;
import io.netty.handler.codec.http.HttpClientCodec;
import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpObjectAggregator;
import io.netty.handler.codec.http.HttpResponseStatus;
import io.netty.handler.codec.http.HttpVersion;
import io.netty.util.concurrent.EventExecutor;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OperationsPerInvocation;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.TearDown;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * One HTTP/1.1 exchange through the server's pipeline, to a route of HttpArena's profiles written in Java and to the
 * same route written in TypeScript: the request is decoded, routed, answered and encoded, and no socket is in it.
 *
 * <p>The exchanges run on the event loop of the server, which is the event loop of TypeScript: a route written in
 * TypeScript runs where its request arrives, as it does in a server. A benchmark thread would be another thread,
 * to which every call would be carried and back. So an invocation hands the loop a batch of exchanges and waits
 * for it, and an operation is one exchange.</p>
 *
 * <p>{@code route} picks what is asked for. The routes that start with {@code JSON_} but {@code JSON} itself are
 * experiments of the TypeScript controller, which the Java one answers with 404.</p>
 *
 * <p>On a machine that does something else as well, compare what the exchanges cost the event loop, which
 * {@link EventLoopProfiler} measures, and not the time that passed.</p>
 *
 * <p>The TypeScript controller is compiled where the build has a TypeScript compiler, which
 * {@code -Pmicronaut.typescript.provision} installs from {@code .github/typescript/package-lock.json}; without one,
 * {@code lang=typescript} fails at set-up.</p>
 *
 * <pre>
 * ./gradlew :benchmarks:jmh -Pmicronaut.typescript.provision -Pjmh.includes=io.micronaut.typescript.benchmark.JsonRouteBenchmark
 * ./gradlew :benchmarks:jmh -Pmicronaut.typescript.provision -Pjmh.includes=io.micronaut.typescript.benchmark.JsonRouteBenchmark \
 *     -Pjmh.benchmarkParameters='lang=typescript;route=JSON' \
 *     -Pjmh.profilers='async:libPath=&lt;libasyncProfiler&gt;;output=collapsed;event=cpu;interval=200000'
 * ./gradlew :benchmarks:jmh -Pmicronaut.typescript.provision -Pjmh.includes=io.micronaut.typescript.benchmark.JsonRouteBenchmark -Pjmh.profilers=gc
 * </pre>
 */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Fork(value = 1, jvmArgsAppend = {"-Xmx1g", "--enable-native-access=ALL-UNNAMED", "--sun-misc-unsafe-memory-access=allow"})
public class JsonRouteBenchmark {

    /** What the beans of this benchmark require as {@code spec.name}, so that no other benchmark of the module has them. */
    static final String SPEC_NAME = "JsonRouteBenchmark";

    private static final int BATCH = 1_000;

    /** The language of the controller: {@code java} or {@code typescript}. */
    @Param({"java", "typescript"})
    public String lang = "java";

    /** What is asked for. */
    @Param({"BASELINE", "JSON"})
    public Route route = Route.JSON;

    private ApplicationContext context;
    private EventExecutor loop;
    private EmbeddedChannel channel;
    private ByteBuf request;
    private int responseLength;

    @Setup(Level.Trial)
    public void setUp() throws Exception {
        context = ApplicationContext.run(Map.of(
            "spec.name", SPEC_NAME,
            "bench.lang", lang,
            // keep "items":[] in the response where the list is empty, as HttpArena's Micronaut entry does
            "micronaut.serde.serialization.inclusion", "always",
            "micronaut.netty.event-loops.default.num-threads", 1,
            "micronaut.server.port", -1,
            "micronaut.server.date-header", false));
        NettyHttpServer server = (NettyHttpServer) context.getBean(EmbeddedServer.class);
        loop = context.getBean(EventLoopGroupRegistry.class).getDefaultEventLoopGroup().next();

        EmbeddedChannel client = new EmbeddedChannel(new HttpClientCodec(), new HttpObjectAggregator(1 << 20));
        FullHttpRequest sent = new DefaultFullHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.GET, route.path);
        sent.headers().add(HttpHeaderNames.HOST, "localhost");
        client.writeOutbound(sent);
        client.flushOutbound();
        request = all(client);

        ByteBuf first = loop.submit(() -> {
            EventLoopProfiler.observe(Thread.currentThread());
            channel = server.buildEmbeddedChannel(false);
            channel.freezeTime();
            return exchange();
        }).get();
        responseLength = first.readableBytes();
        client.writeInbound(first);
        FullHttpResponse response = client.readInbound();
        String body = response.content().toString(StandardCharsets.UTF_8);
        try {
            if (!HttpResponseStatus.OK.equals(response.status()) || !body.contains(route.expected)) {
                throw new IllegalStateException(route + " of the " + lang + " controller answered " + response.status() + " " + (body.length() > 200 ? body.substring(0, 200) : body));
            }
        } finally {
            response.release();
            client.finishAndReleaseAll();
        }
    }

    @TearDown(Level.Trial)
    public void tearDown() throws Exception {
        EventLoopProfiler.finish();
        loop.submit(() -> channel.finishAndReleaseAll()).get();
        request.release();
        context.close();
    }

    /**
     * @throws Exception if the loop fails
     */
    @Benchmark
    @OperationsPerInvocation(BATCH)
    public void exchange1000() throws Exception {
        loop.submit(this::batch).get();
    }

    private void batch() {
        for (int i = 0; i < BATCH; i++) {
            ByteBuf response = exchange();
            int length = response.readableBytes();
            response.release();
            if (length != responseLength) {
                throw new IllegalStateException("An answer of " + length + " bytes, where the first had " + responseLength);
            }
        }
    }

    // on the loop
    private ByteBuf exchange() {
        channel.writeInbound(request.retainedDuplicate());
        channel.runPendingTasks();
        return all(channel);
    }

    private static ByteBuf all(EmbeddedChannel from) {
        CompositeByteBuf whole = Unpooled.compositeBuffer();
        while (true) {
            ByteBuf part = from.readOutbound();
            if (part == null) {
                return whole;
            }
            whole.addComponent(true, part);
        }
    }

    /**
     * What a benchmark asks for.
     */
    public enum Route {
        /** HttpArena's baseline: a sum, as text. */
        BASELINE("/baseline11?a=13&b=42", "55"),
        /** HttpArena's JSON profile: fifty items, written by Micronaut Serialization. */
        JSON("/json/50?m=1", "\"count\":50}"),
        /** An experiment: the response written by JSON.stringify. */
        JSON_STRINGIFY("/json-stringify/50?m=1", "\"count\":50}"),
        /** An experiment: the response built in TypeScript as Java records. */
        JSON_JAVA("/json-java/50?m=1", "\"count\":50}"),
        /** An experiment: the response written by functions of TypeScript that know the properties. */
        JSON_WRITTEN("/json-written/50?m=1", "\"count\":50}"),
        /** An experiment: one call into Java for an item and what it holds. */
        JSON_FLAT("/json-flat/50?m=1", "\"count\":50}"),
        /** An experiment: flat JS-to-Java transfer into columnar arrays with a direct-to-Serde Serializer. */
        JSON_FLAT_SERDE("/json-flat-serde/50?m=1", "\"count\":50}"),
        /** An experiment: flat JS-to-Java transfer writing UTF-8 JSON bytes directly in Java. */
        JSON_FLAT_DIRECT("/json-flat-direct/50?m=1", "\"count\":50}"),
        /** An experiment: the response written as bytes by functions of TypeScript. */
        JSON_BYTES("/json-bytes/50?m=1", "\"count\":50}"),
        /** An experiment: the same, with the parts joined once. */
        JSON_JOINED("/json-joined/50?m=1", "\"count\":50}");

        final String path;
        final String expected;

        Route(String path, String expected) {
            this.path = path;
            this.expected = expected;
        }
    }
}

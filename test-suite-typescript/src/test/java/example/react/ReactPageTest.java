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
package example.react;

import io.micronaut.context.typescript.JsEventLoop;
import io.micronaut.context.typescript.JsRuntime;
import io.micronaut.http.client.HttpClient;
import io.micronaut.http.client.annotation.Client;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.Source;
import org.graalvm.polyglot.Value;
import org.graalvm.polyglot.proxy.ProxyExecutable;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Spike V1: a page of a controller written in TypeScript is rendered by the React module of Micronaut Views in a
 * context an event loop owns, and a render that waits for a timer finishes when Java waits for its promise.
 *
 * <p>The tests need a server bundle of React, named to the build by {@code -Pmicronaut.typescript.react-bundle}.</p>
 */
@MicronautTest
class ReactPageTest {

    private static final String BUNDLE = "views/ssr-components.mjs";
    private static final String HOST_POLYFILLS = "io/micronaut/views/react/host-polyfills.js";

    private final HttpClient client;
    private final EventLoopReactContexts contexts;
    private final JsRuntime runtime;

    ReactPageTest(@Client("/") HttpClient client, EventLoopReactContexts contexts, JsRuntime runtime) {
        this.client = client;
        this.contexts = contexts;
        this.runtime = runtime;
    }

    @BeforeEach
    void needsTheBundle() {
        Assumptions.assumeTrue(getClass().getClassLoader().getResource(BUNDLE) != null, "No React server bundle is on the class path");
    }

    @Test
    void aPageOfATypeScriptControllerIsRenderedOnAnEventLoop() {
        String first = client.toBlocking().retrieve("/pages/hello/Sam");
        String second = client.toBlocking().retrieve("/pages/hello/Ada");

        // the component read the props the controller returned: a property, a Java object, and a method of it
        assertTrue(first.contains("Hello there <!-- -->Sam<!-- -->, I&#x27;m saying hi from SSR React!"), first);
        assertTrue(first.contains("Reading a property works: <!-- -->a property for Sam"), first);
        assertTrue(first.contains("Calling a method works: <!-- -->Goodbye Bob!"), first);
        assertTrue(second.contains("a property for Ada"), second);

        // every render ran on an event loop, in a context of that loop: there are no more contexts than loops
        System.out.println("[react] asked on " + contexts.askedOn() + ", rendered on " + contexts.renderedOn());
        assertFalse(contexts.renderedOn().isEmpty());
        assertTrue(contexts.renderedOn().stream().allMatch(thread -> thread.contains("eventLoopGroup")), contexts.renderedOn().toString());
        assertTrue(contexts.contextCount() <= runtime.group().size(), contexts.contextCount() + " contexts");
    }

    @Test
    void aPageReachesTheMethodsOfATypeScriptDataClassInItsProps() {
        String page = client.toBlocking().retrieve("/pages/typed/Sam");

        // the object in the props is the Java copy of a TypeScript object: the page reads its property, and calls
        // its method, which runs in TypeScript on the event loop that renders the page
        assertTrue(page.contains("Reading a property works: <!-- -->a typed property for Sam"), page);
        assertTrue(page.contains("Calling a method works: <!-- -->Goodbye Bob, from TypeScript!"), page);
    }

    @Test
    void aRenderThatWaitsForATimerFinishesWhenJavaWaitsForIt() throws Exception {
        URL bundle = getClass().getClassLoader().getResource(BUNDLE);
        // A component that is loaded after a timer, inside a boundary that shows a placeholder until then. The
        // script waits until everything is ready, and hands over the bytes of the page.
        String script = """
            export async function render(write) {
                const h = React.createElement;
                const Later = React.lazy(() => new Promise((resolve) =>
                    setTimeout(() => resolve({ default: () => h("p", null, "loaded after a timer") }), 30)));
                const page = h("html", null, h("body", null,
                    h("h1", null, "a page that waits"),
                    h(React.Suspense, { fallback: h("p", null, "still loading") }, h(Later))));
                const stream = await ReactDOMServer.renderToReadableStream(page);
                await stream.allReady;
                const reader = stream.getReader();
                while (true) {
                    const { done, value } = await reader.read();
                    if (done) {
                        break;
                    }
                    write(Array.from(value));
                }
            }
            """;
        // As the React module of Micronaut Views does, the globals React's renderer reaches for when its module is
        // evaluated, such as the MessageChannel of React 19's scheduler, are installed before the bundle
        URL hostPolyfills = getClass().getClassLoader().getResource(HOST_POLYFILLS);
        assertTrue(hostPolyfills != null, "Micronaut Views has no " + HOST_POLYFILLS);
        Source polyfillSource = Source.newBuilder("js", hostPolyfills).build();
        Source bundleSource = Source.newBuilder("js", bundle).mimeType("application/javascript+module").build();
        Source renderSource = Source.newBuilder("js", script, "awaited-render.mjs").mimeType("application/javascript+module").build();
        JsEventLoop loop = runtime.group().loops().get(0);
        ByteArrayOutputStream page = new ByteArrayOutputStream();

        String html = loop.submit(() -> {
            Context context = contexts.context(loop);
            context.eval(polyfillSource);
            Value exports = context.eval(bundleSource);
            Value global = context.getBindings("js");
            global.putMember("React", exports.getMember("React"));
            global.putMember("ReactDOMServer", exports.getMember("ReactDOMServer"));
            Value render = context.eval(renderSource).getMember("render");
            Value promise = render.execute((ProxyExecutable) arguments -> {
                Value bytes = arguments[0];
                for (long i = 0; i < bytes.getArraySize(); i++) {
                    page.write(bytes.getArrayElement(i).asInt());
                }
                return null;
            });
            // Java waits for the promise of the render, which the loop's timers settle
            return loop.toCompletableFuture(promise, ignored -> page.toString(StandardCharsets.UTF_8));
        }).thenCompose(Function.identity()).get(30, TimeUnit.SECONDS);

        assertTrue(html.contains("a page that waits"), html);
        assertTrue(html.contains("loaded after a timer"), html);
        assertEquals(-1, html.indexOf("still loading"), html);
    }
}

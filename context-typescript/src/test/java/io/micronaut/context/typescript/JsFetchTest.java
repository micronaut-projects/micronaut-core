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

import org.graalvm.polyglot.Value;
import org.graalvm.polyglot.proxy.ProxyArray;
import org.graalvm.polyglot.proxy.ProxyExecutable;
import org.graalvm.polyglot.proxy.ProxyObject;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * A response of {@code fetch} whose body is neither read nor cancelled is given up once nothing holds the body, and
 * the signal of its request, which may live as long as the application, does not hold it.
 */
class JsFetchTest extends AbstractJsApiTest {

    // what the client was asked for after it answered
    private final List<String> asked = new CopyOnWriteArrayList<>();
    private JsBean bean;

    @BeforeEach
    void client() {
        // answers every request at once with a body that it is asked for no part of, and keeps nothing of the request
        group.httpClient(new JsHttpClient() {
            @Override
            public boolean isAvailable() {
                return true;
            }

            @Override
            public ProxyObject send(JsEventLoop loop, String method, String url, String[] headers, byte @Nullable [] body, Value listener) {
                loop.execute(() -> listener.invokeMember("head", 200, "OK", ProxyArray.fromArray(), true));
                return ProxyObject.fromMap(Map.of(
                    "pull", (ProxyExecutable) arguments -> asked.add("pull"),
                    "cancel", (ProxyExecutable) arguments -> asked.add("cancel"),
                    "unread", (ProxyExecutable) arguments -> asked.add("unread")));
            }
        });
        modules.module("/app/fetches.js", """
            // one signal for every request, as an application has that gives up what it waits for when it stops
            const stopping = new AbortController();
            let kept = null;
            export class Fetches {
                async status() {
                    return String((await fetch("http://localhost/", { signal: stopping.signal })).status);
                }
                async keep() {
                    kept = await fetch("http://localhost/", { signal: stopping.signal });
                    return String(kept.status);
                }
                async cancelKept() {
                    await kept.body.cancel();
                    kept = null;
                    return "cancelled";
                }
                async stop() {
                    stopping.abort();
                    return kept === null ? "nothing kept" : kept.text().then(() => "read", (e) => e.name);
                }
                async abortWithAListenerThatThrows() {
                    const controller = new AbortController();
                    controller.signal.addEventListener("abort", () => {
                        throw new Error("a listener failed");
                    });
                    const response = await fetch("http://localhost/", { signal: controller.signal });
                    const read = response.text().then(() => "read", (e) => e.name);
                    controller.abort();
                    return read;
                }
                async turn() {
                    await new Promise((resolve) => setTimeout(resolve, 10));
                    return "turned";
                }
            }
            """);
        bean = new JsBean(group, "/app/fetches.js", "Fetches");
    }

    @Test
    void aBodyThatNothingHoldsIsGivenUpThoughTheSignalOfItsRequestLivesOn() throws Exception {
        assertEquals("200", bean.callAsync("status", STRING).get(10, TimeUnit.SECONDS));

        collect(50, "unread");

        assertEquals(List.of("unread"), asked);
        // and the signal says nothing to a request that is gone
        assertEquals("nothing kept", bean.callAsync("stop", STRING).get(10, TimeUnit.SECONDS));
        assertEquals(List.of("unread"), asked);
    }

    @Test
    void aResponseThatIsKeptIsNotGivenUpAndIsStillAborted() throws Exception {
        assertEquals("200", bean.callAsync("keep", STRING).get(10, TimeUnit.SECONDS));

        collect(5, "unread");

        assertEquals(List.of(), asked);
        // the signal still reaches the body that is kept, which the collections did not take from it
        assertEquals("AbortError", bean.callAsync("stop", STRING).get(10, TimeUnit.SECONDS));
        assertEquals(List.of("cancel"), asked);
    }

    @Test
    void aBodyThatIsCancelledIsNotGivenUpASecondTime() throws Exception {
        assertEquals("200", bean.callAsync("keep", STRING).get(10, TimeUnit.SECONDS));
        assertEquals("cancelled", bean.callAsync("cancelKept", STRING).get(10, TimeUnit.SECONDS));

        collect(5, "unread");

        assertEquals(List.of("cancel"), asked);
        assertEquals("nothing kept", bean.callAsync("stop", STRING).get(10, TimeUnit.SECONDS));
        assertEquals(List.of("cancel"), asked);
    }

    @Test
    void anAbortCancelsAResponseThoughAListenerBeforeItThrows() throws Exception {
        List<String> uncaught = new CopyOnWriteArrayList<>();
        group.loops().get(0).onUncaughtError(error -> uncaught.add(error.getMessage()));

        assertEquals("AbortError", bean.callAsync("abortWithAListenerThatThrows", STRING).get(10, TimeUnit.SECONDS));

        assertEquals(List.of("pull", "cancel"), asked);
        assertEquals(List.of("Error: a listener failed"), uncaught);
    }

    // Collects garbage and lets the loop turn, until the client was asked for something or the rounds are over
    private void collect(int rounds, String until) throws Exception {
        for (int round = 0; round < rounds && !asked.contains(until); round++) {
            System.gc();
            bean.callAsync("turn", STRING).get(10, TimeUnit.SECONDS);
        }
    }
}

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

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * {@code fetch} follows a redirect itself, as the Fetch standard says, so that the response has the URL it came from
 * and says that it was redirected; and a request whose body is a stream that stalls is ended by its signal.
 */
class JsFetchRedirectTest extends AbstractJsApiTest {

    // every request the client was asked to send: the method, the URL, the authorization header, the host header where
    // there is one, and the body's size
    private final List<String> sent = new CopyOnWriteArrayList<>();
    private volatile boolean follows = true;
    private JsBean bean;

    @BeforeEach
    void client() {
        group.httpClient(new JsHttpClient() {
            @Override
            public boolean isAvailable() {
                return true;
            }

            @Override
            public boolean followsRedirects() {
                return follows;
            }

            @Override
            public ProxyObject send(JsEventLoop loop, String method, String url, String[] headers, byte @Nullable [] body, Value listener) {
                String authorization = "-";
                String host = "";
                for (int i = 0; i < headers.length; i += 2) {
                    if (headers[i].equals("authorization")) {
                        authorization = headers[i + 1];
                    } else if (headers[i].equals("host")) {
                        host = " host=" + headers[i + 1];
                    }
                }
                sent.add(method + " " + url + " " + authorization + host + " " + (body == null ? "-" : body.length));
                String path = URI.create(url).getPath();
                List<Object> answered = new ArrayList<>();
                int status = 200;
                if (path.equals("/old")) {
                    status = 302;
                    answered.add("location");
                    answered.add("/new#part");
                } else if (path.equals("/posted")) {
                    status = 303;
                    answered.add("location");
                    answered.add("/seen");
                } else if (path.equals("/kept")) {
                    status = 307;
                    answered.add("location");
                    answered.add("/seen");
                } else if (path.equals("/away")) {
                    status = 301;
                    answered.add("location");
                    answered.add("https://elsewhere.test/landed");
                } else if (path.equals("/circle")) {
                    status = 302;
                    answered.add("location");
                    answered.add("/circle");
                }
                int code = status;
                loop.execute(() -> listener.invokeMember("head", code, code == 200 ? "OK" : "Moved", ProxyArray.fromList(answered), false));
                return ProxyObject.fromMap(Map.of(
                    "pull", (ProxyExecutable) arguments -> null,
                    "cancel", (ProxyExecutable) arguments -> null));
            }
        });
        modules.module("/app/redirects.js", """
            const describe = (response) => [response.status, response.url, response.redirected].join(" ");
            export class Redirects {
                async follow() {
                    return describe(await fetch("http://localhost/old", { headers: { authorization: "secret" } }));
                }
                async seeOther() {
                    return describe(await fetch("http://localhost/posted", { method: "POST", body: "abc" }));
                }
                async keep() {
                    return describe(await fetch("http://localhost/kept", { method: "POST", body: "abc" }));
                }
                async away() {
                    return describe(await fetch("http://localhost/away", { headers: { authorization: "secret", host: "localhost" } }));
                }
                async circle() {
                    return fetch("http://localhost/circle").then(describe, (e) => e.name + ": " + e.message);
                }
                async manual() {
                    const response = await fetch("http://localhost/old", { redirect: "manual" });
                    return describe(response) + " " + response.headers.get("location");
                }
                async refused() {
                    return fetch("http://localhost/old", { redirect: "error" }).then(describe, (e) => e.name + ": " + e.message);
                }
                async stalled() {
                    let cancelled = "not cancelled";
                    const body = new ReadableStream({
                        start(controller) {
                            controller.enqueue(new Uint8Array([1, 2]));
                        },
                        cancel(reason) {
                            cancelled = "cancelled: " + reason.name;
                        }
                    });
                    const controller = new AbortController();
                    setTimeout(() => controller.abort(), 20);
                    const outcome = await fetch("http://localhost/upload", { method: "POST", body, duplex: "half", signal: controller.signal })
                        .then(describe, (e) => e.name);
                    return outcome + ", " + cancelled;
                }
            }
            """);
        bean = new JsBean(group, "/app/redirects.js", "Redirects");
    }

    @Test
    void aResponseThatRedirectsIsFollowedAndTheResponseHasTheURLItCameFrom() throws Exception {
        assertEquals("200 http://localhost/new true", call("follow"));
        // the fragment of the location is not sent, and the credentials go to the same origin
        assertEquals(List.of("GET http://localhost/old secret -", "GET http://localhost/new#part secret -"), sent);
    }

    @Test
    void seeOtherBecomesAGetWithoutABody() throws Exception {
        assertEquals("200 http://localhost/seen true", call("seeOther"));
        assertEquals(List.of("POST http://localhost/posted - 3", "GET http://localhost/seen - -"), sent);
    }

    @Test
    void aTemporaryRedirectSendsTheMethodAndTheBodyAgain() throws Exception {
        assertEquals("200 http://localhost/seen true", call("keep"));
        assertEquals(List.of("POST http://localhost/kept - 3", "POST http://localhost/seen - 3"), sent);
    }

    @Test
    void theCredentialsAndTheHostOfARequestAreNotSentToAnotherOrigin() throws Exception {
        assertEquals("200 https://elsewhere.test/landed true", call("away"));
        assertEquals(List.of("GET http://localhost/away secret host=localhost -", "GET https://elsewhere.test/landed - -"), sent);
    }

    @Test
    void moreThanTwentyRedirectsFail() throws Exception {
        assertEquals("TypeError: fetch failed: more than 20 redirects", call("circle"));
        assertEquals(21, sent.size());
    }

    @Test
    void aManualRedirectIsTheResponse() throws Exception {
        assertEquals("302 http://localhost/old false /new#part", call("manual"));
        assertEquals(1, sent.size());
    }

    @Test
    void anErrorRedirectRejects() throws Exception {
        assertEquals("TypeError: fetch failed: the response redirects, and the request says redirect: \"error\"", call("refused"));
    }

    @Test
    void aClientThatDoesNotFollowRedirectsGivesTheResponseThatRedirects() throws Exception {
        follows = false;
        assertEquals("302 http://localhost/old false", call("follow"));
        assertEquals(1, sent.size());
    }

    @Test
    void anAbortEndsTheReadingOfABodyThatStalls() throws Exception {
        assertEquals("AbortError, cancelled: AbortError", call("stalled"));
        assertEquals(List.of(), sent);
    }

    private String call(String method) throws Exception {
        return bean.callAsync(method, STRING).get(10, TimeUnit.SECONDS);
    }
}

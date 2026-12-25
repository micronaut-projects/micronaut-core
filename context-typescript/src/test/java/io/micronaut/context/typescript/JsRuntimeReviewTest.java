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

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.graalvm.polyglot.Value;
import org.graalvm.polyglot.proxy.ProxyArray;
import org.graalvm.polyglot.proxy.ProxyExecutable;
import org.graalvm.polyglot.proxy.ProxyObject;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What a review of the JavaScript of the run time found: the bytes that cross between Java and JavaScript, the
 * decoding of UTF-8, and the parts of the web APIs and of the modules of Node.js that did not do what their standards
 * say.
 */
class JsRuntimeReviewTest extends AbstractJsApiTest {

    private static final String EXPECTED = "runtime-review.txt";

    private JsBean bean;

    @BeforeEach
    void module() {
        bean = bean("runtime-review.js", "RuntimeReview");
    }

    @Test
    void javaGivesJavaScriptItsBytesInOnePiece() throws Exception {
        assertReturns(bean, EXPECTED, "bytes");
    }

    @Test
    void aFatalDecoderRefusesWhatIsNoUtf8() throws Exception {
        assertReturns(bean, EXPECTED, "decoding");
    }

    @Test
    void headersUrlsAndBuffersReadAsBefore() throws Exception {
        assertReturns(bean, EXPECTED, "headers");
        assertReturns(bean, EXPECTED, "urls");
        assertReturns(bean, EXPECTED, "buffers");
    }

    @Test
    void aPipeLetsGoOfItsSignalOnceItEnds() throws Exception {
        assertReturns(bean, EXPECTED, "pipes");
    }

    @Test
    void aStreamQueuesAsItsStrategyMeasures() throws Exception {
        assertReturns(bean, EXPECTED, "strategies");
    }

    @Test
    void aSignalThatIsAbortedAddsNoListener() throws Exception {
        assertReturns(bean, EXPECTED, "aborted");
    }

    @Test
    void theHostOfAUrlIsSetAsTheStandardSays() throws Exception {
        assertReturns(bean, EXPECTED, "hosts");
    }

    @Test
    void aListenerAddedOnceIsRemovedAloneWhenItFires() throws Exception {
        assertReturns(bean, EXPECTED, "emitters");
    }

    @Test
    void anAssertionAsksAClassWhetherWhatWasThrownIsOneOfIts() throws Exception {
        assertReturns(bean, EXPECTED, "assertions");
        assertReturns(bean, EXPECTED, "rejections");
    }

    @Test
    void whatIsAskedForItsTurnsWithAContextIsAskedAsTheEngineAsksIt() throws Exception {
        String seen = bean("runtime-turns.js", "Turns").callAsync("asked", STRING).get(30, TimeUnit.SECONDS);
        // the number of steps where both were asked the same, and otherwise the steps of each
        assertTrue(seen.matches("\\{(\"\\w+\":\\d+,?)+}"), seen);
    }

    @Test
    void aMapIsCopiedWithEveryKeyAsAPropertyOfTheObjectAndOfNoOther() throws Exception {
        JsEventLoop loop = group.contexts().iterator().next();
        Map<String, Object> body = Map.of("__proto__", Map.of("level", 1));
        String seen = loop.submit(() -> {
            Value look = loop.context().eval("js", "(o) => JSON.stringify([o, Object.keys(o), o.level ?? 'none', Object.getPrototypeOf(o) === Object.prototype])");
            return look.execute(JsConversions.copyToJs(loop, body)).asString() + look.execute(JsConversions.copyToJs(loop, body, "R(.)")).asString();
        }).get(30, TimeUnit.SECONDS);
        String copied = """
            [{"__proto__":{"level":1}},["__proto__"],"none",true]""";
        assertEquals(copied + copied, seen);
    }

    @Test
    void aPathIsNotResolvedAgainstAWorkingDirectoryOfWindows() throws Exception {
        assertReturns(bean, EXPECTED, "paths");
    }

    @Test
    void aResponseWithAHeaderThatIsNotValidFailsTheFetch() throws Exception {
        List<String> asked = client();

        assertReturns(bean, EXPECTED, "badHeaders");
        assertEquals(List.of("cancel"), asked);
    }

    @Test
    void aBodyArrivesInChunksOfJavaAndAMultipartFormIsRefused() throws Exception {
        client();

        assertReturns(bean, EXPECTED, "body");
    }

    // A client that answers a request for /bad with a header that has a space in its name, and any other with a
    // body that is one chunk of 64 KiB
    private List<String> client() {
        List<String> asked = new CopyOnWriteArrayList<>();
        byte[] bytes = new byte[65536];
        for (int i = 0; i < bytes.length; i++) {
            bytes[i] = (byte) i;
        }
        group.httpClient(new JsHttpClient() {
            @Override
            public boolean isAvailable() {
                return true;
            }

            @Override
            public ProxyObject send(JsEventLoop loop, String method, String url, String[] headers, byte @Nullable [] body, Value listener) {
                boolean bad = url.endsWith("/bad");
                loop.execute(() -> listener.invokeMember("head", 200, "OK",
                    bad ? ProxyArray.fromArray("bad name", "x") : ProxyArray.fromArray("content-type", "multipart/form-data; boundary=x"), !bad));
                return ProxyObject.fromMap(Map.of(
                    "pull", (ProxyExecutable) arguments -> {
                        loop.execute(() -> {
                            listener.invokeMember("chunk", JsEventLoop.toJsBytes(bytes.clone()));
                            listener.invokeMember("end");
                        });
                        return null;
                    },
                    "cancel", (ProxyExecutable) arguments -> asked.add("cancel"),
                    "unread", (ProxyExecutable) arguments -> asked.add("unread")));
            }
        });
        return asked;
    }

    @Test
    void theTraceOfTheConsoleOfAModuleStartsAtItsCaller() {
        String name = "io.micronaut.context.typescript.review";
        Logger logger = (Logger) LoggerFactory.getLogger(name);
        ListAppender<ILoggingEvent> logged = new ListAppender<>();
        logged.start();
        logger.addAppender(logged);
        logger.setLevel(Level.TRACE);
        try {
            assertEquals("traced", bean.call("trace", STRING, name));
            assertEquals(1, logged.list.size());
            String message = logged.list.get(0).getFormattedMessage();
            assertTrue(message.startsWith("Trace: here\n    at caller (/app/runtime-review.js:"), message);
        } finally {
            logger.detachAppender(logged);
            logger.setLevel(null);
        }
    }
}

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
import org.graalvm.polyglot.Context;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What tells JavaScript where it runs and takes what it logs: {@code process}, {@code console}, and which of the
 * names of the minimum common API of WinterTC the global object has.
 */
class JsPlatformApisTest extends AbstractJsApiTest {

    // The names of the Minimum Common Web Platform API of WinterTC, each with what typeof says of it here. The list
    // is written from memory of the specification, and is what the guide says is there and is not.
    private static final Map<String, String> COMMON_API = new TreeMap<>(Map.ofEntries(
        Map.entry("AbortController", "function"), Map.entry("AbortSignal", "function"), Map.entry("Blob", "function"),
        Map.entry("ByteLengthQueuingStrategy", "function"), Map.entry("CountQueuingStrategy", "function"), Map.entry("Crypto", "function"),
        Map.entry("CryptoKey", "function"), Map.entry("DOMException", "function"), Map.entry("Event", "function"), Map.entry("EventTarget", "function"),
        Map.entry("File", "function"), Map.entry("FormData", "function"), Map.entry("Headers", "function"), Map.entry("ReadableStream", "function"),
        Map.entry("ReadableStreamDefaultController", "function"), Map.entry("ReadableStreamDefaultReader", "function"), Map.entry("Request", "function"),
        Map.entry("Response", "function"), Map.entry("SubtleCrypto", "function"), Map.entry("TextDecoder", "function"), Map.entry("TextDecoderStream", "function"),
        Map.entry("TextEncoder", "function"), Map.entry("TextEncoderStream", "function"), Map.entry("TransformStream", "function"),
        Map.entry("TransformStreamDefaultController", "function"), Map.entry("URL", "function"), Map.entry("URLSearchParams", "function"),
        Map.entry("WritableStream", "function"), Map.entry("WritableStreamDefaultController", "function"), Map.entry("WritableStreamDefaultWriter", "function"),
        Map.entry("globalThis", "object"), Map.entry("self", "object"), Map.entry("atob", "function"), Map.entry("btoa", "function"), Map.entry("console", "object"),
        Map.entry("crypto", "object"), Map.entry("crypto.subtle", "object"), Map.entry("crypto.getRandomValues", "function"), Map.entry("crypto.randomUUID", "function"),
        Map.entry("navigator.userAgent", "string"), Map.entry("performance.now", "function"), Map.entry("performance.timeOrigin", "number"),
        Map.entry("queueMicrotask", "function"), Map.entry("reportError", "function"), Map.entry("setTimeout", "function"), Map.entry("clearTimeout", "function"),
        Map.entry("setInterval", "function"), Map.entry("clearInterval", "function"), Map.entry("structuredClone", "function"),
        // there where the application has an HTTP client, which this test has not
        Map.entry("fetch", "undefined"),
        // not written
        Map.entry("CompressionStream", "undefined"), Map.entry("DecompressionStream", "undefined"), Map.entry("ErrorEvent", "undefined"),
        Map.entry("PromiseRejectionEvent", "undefined"), Map.entry("Performance", "undefined"), Map.entry("ReadableByteStreamController", "undefined"),
        Map.entry("ReadableStreamBYOBReader", "undefined"), Map.entry("ReadableStreamBYOBRequest", "undefined"), Map.entry("URLPattern", "undefined"),
        Map.entry("WebAssembly", "undefined"), Map.entry("onerror", "undefined"), Map.entry("onunhandledrejection", "undefined"),
        Map.entry("onrejectionhandled", "undefined")));

    private JsBean bean;
    private Logger logger;
    private ListAppender<ILoggingEvent> logged;

    @BeforeEach
    void module() {
        bean = bean("platform-apis.js", "PlatformApis");
        logger = (Logger) LoggerFactory.getLogger(JsConsole.LOGGER);
        logged = new ListAppender<>();
        logged.start();
        logger.addAppender(logged);
        logger.setLevel(Level.TRACE);
    }

    @AfterEach
    void detach() {
        logger.detachAppender(logged);
        logger.setLevel(null);
    }

    private List<String> events() {
        List<String> events = new ArrayList<>();
        for (ILoggingEvent event : logged.list) {
            events.add(event.getLevel() + " " + event.getFormattedMessage());
        }
        return events;
    }

    @Test
    void theProcessHasTheEnvironmentOfTheJvmAndNothingOfNode() {
        Map<String, String> env = System.getenv();
        String name = env.containsKey("PATH") ? "PATH" : env.keySet().iterator().next();

        String seen = bean.call("process", STRING, name);

        assertEquals("{\"type\":\"object\",\"tag\":\"[object process]\",\"value\":" + json(env.get(name)) + ",\"count\":" + env.size() + ",\"assigned\":\"assigned\","
            + "\"missing\":true,\"platform\":" + json(JsProcess.platform()) + ",\"arch\":" + json(JsProcess.arch()) + ",\"pid\":" + ProcessHandle.current().pid()
            + ",\"cwd\":" + json(System.getProperty("user.dir")) + ",\"node\":[\"undefined\",\"undefined\",\"undefined\",\"undefined\",\"undefined\",\"undefined\","
            + "\"undefined\",\"undefined\",\"undefined\",\"undefined\"],\"graalvm\":\"string\"}", seen);
        // what was assigned is of the context, and no variable of the JVM
        assertEquals(null, System.getenv("MICRONAUT_TEST_ASSIGNED"));
    }

    @Test
    void thePlatformAndArchitectureAreNamedAsNodeNamesThem() {
        String os = System.getProperty("os.name").toLowerCase(java.util.Locale.ROOT);
        String expected = os.contains("mac") ? "darwin" : os.contains("windows") ? "win32" : os.contains("linux") ? "linux" : JsProcess.platform();

        assertEquals(expected, JsProcess.platform());
        assertTrue(List.of("x64", "arm64", "ia32").contains(JsProcess.arch()) || JsProcess.arch().equals(System.getProperty("os.arch").toLowerCase(java.util.Locale.ROOT)),
            JsProcess.arch());
    }

    @Test
    void theGlobalObjectIsSelfAndANavigatorNamesTheRunTime() {
        assertEquals("{\"self\":true,\"agent\":\"Micronaut (GraalJS)\",\"navigator\":\"[object Navigator]\"}", bean.call("where", STRING));
    }

    @Test
    void aReportedErrorGoesToWhatHandlesUncaughtErrors() throws Exception {
        CompletableFuture<Throwable> uncaught = new CompletableFuture<>();
        group.loops().get(0).onUncaughtError(uncaught::complete);

        assertEquals("reported", bean.call("report", STRING));

        Throwable reported = uncaught.get(10, TimeUnit.SECONDS);
        assertTrue(reported.getMessage().contains("reported"), reported.toString());
    }

    @Test
    void theConsoleLogsEachMethodAtItsLevelWithItsArgumentsFormatted() {
        assertEquals("[object console]", bean.call("console", STRING));

        assertEquals(List.of(
            "INFO hello world, 3 items { a: 1 } [ 1, 'two' ]",
            "INFO info Map(1) { 'k' => 1 }",
            "DEBUG debug 'quoted'",
            "WARN warn null undefined 1n",
            "ERROR error {\"broken\":true}",
            "ERROR Assertion failed: failed check",
            "ERROR Assertion failed",
            "INFO default: 1",
            "INFO default: 2",
            "INFO named: 1",
            "INFO default: 1",
            "INFO group",
            "INFO   inner\n  lines",
            "WARN     deeper",
            "INFO outer",
            "INFO { a: [Object] }",
            "INFO [ 1, 2 ]",
            "WARN Warning: No such label 'never started' for console.timeEnd()",
            "INFO ",
            "INFO own text"), events());
        assertEquals(JsConsole.LOGGER, logged.list.get(0).getLoggerName());
    }

    @Test
    void aTraceLogsTheStackAndATimerWhatHasPassed() throws Exception {
        assertEquals("traced", bean.call("trace", STRING));
        assertEquals("timed", bean.callAsync("timer", STRING).get(10, TimeUnit.SECONDS));

        List<String> events = events();
        assertEquals(3, events.size(), events.toString());
        assertTrue(events.get(0).startsWith("TRACE Trace: where am I\n    at here (/app/platform-apis.js:"), events.get(0));
        assertTrue(events.get(1).matches("INFO work: \\d+\\.\\d{3}ms half"), events.get(1));
        assertTrue(events.get(2).matches("INFO work: \\d+\\.\\d{3}ms"), events.get(2));
    }

    @Test
    void nothingIsFormattedForALevelThatIsOff() {
        logger.setLevel(Level.WARN);

        // of a debug message, a trace and a warning, the warning alone asks its argument for its text
        int formatted = bean.call("quiet", value -> value.asInt());
        assertEquals(1, formatted);
        assertEquals(List.of("WARN costly"), events());
    }

    @Test
    void aSecondContextOfALoopLogsWithoutTheModulesOfTheApplication() throws Exception {
        JsEventLoop loop = group.loops().get(0);

        loop.submit(() -> {
            Context second = loop.newContext(builder -> { });
            second.eval("js", "console.log('from the second', { a: [1] }); console.error('%d%%', 50);");
            return null;
        }).get(10, TimeUnit.SECONDS);

        assertEquals(List.of("INFO from the second { a: [ 1 ] }", "ERROR 50%"), events());
    }

    @Test
    void theGlobalObjectHasTheseNamesOfTheMinimumCommonApi() {
        StringBuilder names = new StringBuilder("[");
        COMMON_API.keySet().forEach(name -> names.append(names.length() > 1 ? "," : "").append(json(name)));

        String found = bean.call("globals", STRING, names.append(']').toString());

        StringBuilder expected = new StringBuilder("{");
        COMMON_API.forEach((name, type) -> expected.append(expected.length() > 1 ? "," : "").append(json(name)).append(':').append(json(type)));
        assertEquals(expected.append('}').toString(), found);
    }

    @Test
    void anErrorOfTheHostIsWhatItsToStringGives() {
        modules.module("/app/logs.js", "export class Logs { run(error, list) { console.error('failed:', error); console.log(list); return 'done'; } }");

        assertEquals("done", new JsBean(group, "/app/logs.js", "Logs").call("run", STRING, new IllegalStateException("of Java"), new StringBuilder("text of Java")));

        assertEquals(List.of("ERROR failed: java.lang.IllegalStateException: of Java", "INFO text of Java"), events());
        assertInstanceOf(String.class, logged.list.get(0).getMessage());
    }

    private static String json(String text) {
        return '"' + text.replace("\\", "\\\\").replace("\"", "\\\"") + '"';
    }
}

package io.micronaut.dev.test.report;

import io.micronaut.dev.CompileFailure;
import io.micronaut.dev.compile.CompileDiagnostic;
import io.micronaut.dev.compile.SourceKind;
import io.micronaut.dev.livereload.LiveReloadServer;
import io.micronaut.dev.livereload.netty.NettyLiveReloadServerFactory;
import io.micronaut.dev.test.TestFailure;
import io.micronaut.dev.test.TestId;
import io.micronaut.dev.test.TestOutcome;
import io.micronaut.dev.test.TestOutput;
import io.micronaut.dev.test.TestRunStarted;
import io.micronaut.dev.test.TestRunSummary;
import io.micronaut.dev.test.TestSelection;
import io.micronaut.dev.test.TestStatus;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HtmlTestReportTest {

    private static final TestId ADDS = new TestId("[engine:junit-jupiter]/[class:example.CalculatorTest]/[method:adds()]", "example.CalculatorTest", "adds()", "adds()");
    private static final TestId FAILS = new TestId("[engine:junit-jupiter]/[class:example.CalculatorTest]/[method:fails()]", "example.CalculatorTest", "fails()", "fails()");
    private static final TestId OTHER = new TestId("[engine:junit-jupiter]/[class:example.OtherTest]/[method:works()]", "example.OtherTest", "works()", "works()");

    @Test
    void thePageHoldsTheLatestResultsTheLogoAndLinksFramesToTheirSources(@TempDir Path directory) throws Exception {
        Path sources = directory.resolve("src");
        Path calculator = sources.resolve("example/CalculatorTest.java");
        Files.createDirectories(calculator.getParent());
        Files.writeString(calculator, "package example;");
        Path report = directory.resolve("report");
        HtmlTestReport html = new HtmlTestReport(report, null, List.of(sources));

        run(html, TestSelection.all(), true);

        String page = Files.readString(report.resolve("index.html"));
        String state = Files.readString(report.resolve("state.json"));
        assertTrue(page.contains("aria-label=\"Micronaut\""), "the logo is inlined");
        assertFalse(page.contains("<!--logo-->"));
        assertFalse(page.contains("/*state*/null"), "the state is embedded");
        assertTrue(page.contains(state), "the page embeds the state it was written with");
        // output that would end the script element is escaped
        assertFalse(page.contains("</script><b>"));
        assertTrue(state.contains("\\u003c/script\\u003e\\u003cb\\u003e"));
        assertTrue(state.contains("\"example/CalculatorTest.java\":\"" + calculator.toAbsolutePath().normalize().toString().replace("\\", "\\\\") + "\""));
        assertTrue(state.contains("\"status\":\"failed\""));
        assertTrue(state.contains("\"message\":\"wrong sum\""));
        // a Java failure is headed by its type
        assertTrue(state.contains("\"type\":\"org.opentest4j.AssertionFailedError\",\"showType\":true"), state);
        assertTrue(state.contains("\"history\":[{"));
        assertTrue(state.contains("\"running\":null"));
        assertTrue(state.contains("\"live\":false"));
        assertNull(html.url());
        // the test console shows the page to open after every run: the file, with no server
        assertEquals(report.resolve("index.html").toUri().toString(), html.location());
        // what tells a reader whether continuous testing runs: the process, when it started, and no served report
        ProcessHandle process = ProcessHandle.current();
        assertTrue(state.contains("\"pid\":" + process.pid() + ","), state);
        process.info().startInstant().ifPresent(started -> assertTrue(state.contains("\"pidStartedAt\":\"" + started + "\""), state));
        assertTrue(state.contains("\"url\":null"), state);
    }

    @Test
    void deletedClassesLeaveTheReportAndACompileFailureIsShownUntilItCompilesAgain(@TempDir Path directory) throws Exception {
        HtmlTestReport html = new HtmlTestReport(directory, null, List.of());
        run(html, TestSelection.all(), true);
        assertTrue(html.state().contains("example.OtherTest"));

        html.testClassesRemoved(Set.of("example.OtherTest"));
        assertFalse(html.state().contains("example.OtherTest"));
        assertFalse(Files.readString(directory.resolve("state.json")).contains("example.OtherTest"));

        html.compilationFailed(new CompileFailure(SourceKind.JAVA,
            List.of(new CompileDiagnostic(CompileDiagnostic.Severity.ERROR, "cannot find symbol", directory.resolve("Broken.java"), 3, 7)), Instant.now()));
        String failed = Files.readString(directory.resolve("state.json"));
        assertTrue(failed.contains("\"compileFailure\":{\"kind\":\"java\""));
        assertTrue(failed.contains("cannot find symbol"));
        assertTrue(failed.contains("example.CalculatorTest"), "the last results stand");

        html.compilationRecovered();
        assertTrue(Files.readString(directory.resolve("state.json")).contains("\"compileFailure\":null"));
    }

    @Test
    void theServerServesThePageAndAnOpenPageFollowsTheRunTestByTest(@TempDir Path directory) throws Exception {
        try (LiveReloadServer server = new NettyLiveReloadServerFactory().start(0)) {
            HtmlTestReport html = new HtmlTestReport(directory, server, List.of(), "/reports/tests/");
            assertEquals("http://localhost:" + server.port() + "/reports/tests/", html.url());
            assertEquals(html.url(), html.location());
            HttpClient client = HttpClient.newHttpClient();
            LinkedBlockingQueue<String> events = listen(client, server);

            run(html, TestSelection.ofClasses(Set.of("example.CalculatorTest"), "1 class affected by CalculatorTest.java"), true);

            String started = events.poll(10, TimeUnit.SECONDS);
            assertNotNull(started);
            assertTrue(started.startsWith("{\"type\":\"run-started\""), started);
            assertTrue(started.contains("1 class affected"));
            String testStarted = events.poll(10, TimeUnit.SECONDS);
            assertNotNull(testStarted);
            assertTrue(testStarted.contains("\"type\":\"test-started\""), testStarted);
            String finished = next(events, "test-finished");
            assertTrue(finished.contains("\"className\":\"example.CalculatorTest\""));
            String state = next(events, "state");
            assertTrue(state.contains("\"live\":true"));
            assertTrue(state.contains("\"url\":\"http://localhost:" + server.port() + "/reports/tests/\""), state);
            assertTrue(state.contains("\"pid\":" + ProcessHandle.current().pid() + ","), state);

            HttpResponse<String> page = client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.port() + "/reports/tests/")).build(),
                HttpResponse.BodyHandlers.ofString());
            assertEquals(200, page.statusCode());
            assertTrue(page.body().contains("aria-label=\"Micronaut\""));
            HttpResponse<String> json = client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.port() + "/reports/tests/state.json")).build(),
                HttpResponse.BodyHandlers.ofString());
            assertEquals(200, json.statusCode());
            assertTrue(json.body().startsWith("{\"version\":1"));
        }
    }

    @Test
    void aSnapshotTakenDuringARunHoldsTheTestsFinishedSoFar(@TempDir Path directory) throws Exception {
        HtmlTestReport html = new HtmlTestReport(directory, null, List.of());
        html.runStarted(new TestRunStarted("run-1", "junit-platform", TestSelection.all(), Instant.now()));
        html.testStarted(ADDS);
        html.testFinished(ADDS, new TestOutcome(TestStatus.PASSED, Duration.ofMillis(3), null, null));

        assertTrue(html.state().contains("\"current\":[{\"className\":\"example.CalculatorTest\",\"test\":{\"id\":\"" + ADDS.uniqueId()));
        // the first test of a run saves the snapshot a page opening now reads
        assertTrue(Files.readString(directory.resolve("state.json")).contains("\"finished\":1"));

        html.runFinished(new TestRunSummary("run-1", 1, 0, 0, 0, Duration.ofMillis(3), false, true));
        assertTrue(html.state().contains("\"current\":[]"));
    }

    @Test
    void aProductBuiltOnMicronautPutsItsOwnLogoInTheHeader(@TempDir Path directory) throws Exception {
        Path brand = Files.createDirectories(directory.resolve("META-INF/micronaut-dev/test-report"));
        Files.writeString(brand.resolve("brand.properties"), "name=Pyronaut & co\nlogo=brand/wordmark.png\n");
        Files.createDirectories(directory.resolve("brand"));
        Files.write(directory.resolve("brand/wordmark.png"), new byte[] {(byte) 0x89, 'P', 'N', 'G'});

        try (java.net.URLClassLoader loader = new java.net.URLClassLoader(new java.net.URL[] {directory.toUri().toURL()}, null)) {
            assertEquals("<img src=\"data:image/png;base64,iVBORw==\" alt=\"Pyronaut &amp; co\">", HtmlTestReport.logo(loader));
        }
        // without a brand, the Micronaut logo
        assertTrue(HtmlTestReport.logo(getClass().getClassLoader()).contains("aria-label=\"Micronaut\""));
    }

    @Test
    void aBrandsSvgLogoIsInlinedAndOtherImagesEmbedded(@TempDir Path directory) throws Exception {
        Path brand = Files.createDirectories(directory.resolve("META-INF/micronaut-dev/test-report"));
        Files.createDirectories(directory.resolve("brand"));
        Files.writeString(directory.resolve("brand/logo.svg"), "<?xml version=\"1.0\"?>\n<svg aria-label=\"Brand\"></svg>\n");
        Files.write(directory.resolve("brand/logo.webp"), new byte[] {1, 2, 3});
        Files.write(directory.resolve("brand/logo.jpg"), new byte[] {1, 2, 3});

        Files.writeString(brand.resolve("brand.properties"), "logo=brand/logo.svg\n");
        assertEquals("<svg aria-label=\"Brand\"></svg>", logo(directory));
        Files.writeString(brand.resolve("brand.properties"), "logo=brand/logo.webp\n");
        assertEquals("<img src=\"data:image/webp;base64,AQID\" alt=\"Logo\">", logo(directory));
        Files.writeString(brand.resolve("brand.properties"), "name=<Brand>\nlogo=brand/logo.jpg\n");
        assertEquals("<img src=\"data:image/jpeg;base64,AQID\" alt=\"&lt;Brand&gt;\">", logo(directory));
    }

    @Test
    void aBrandThatCannotBeReadKeepsTheMicronautLogo(@TempDir Path directory) throws Exception {
        Path brand = Files.createDirectories(directory.resolve("META-INF/micronaut-dev/test-report"));
        // a logo that is not there
        Files.writeString(brand.resolve("brand.properties"), "name=Brand\nlogo=brand/missing.svg\n");
        assertTrue(logo(directory).contains("aria-label=\"Micronaut\""));
        // a malformed escape
        Files.writeString(brand.resolve("brand.properties"), "name=\\uZZZZ\nlogo=brand/logo.svg\n");
        assertTrue(logo(directory).contains("aria-label=\"Micronaut\""));
        // a brand naming no logo
        Files.writeString(brand.resolve("brand.properties"), "name=Brand\n");
        assertTrue(logo(directory).contains("aria-label=\"Micronaut\""));
    }

    private static String logo(Path directory) throws Exception {
        try (java.net.URLClassLoader loader = new java.net.URLClassLoader(new java.net.URL[] {directory.toUri().toURL()}, HtmlTestReport.class.getClassLoader())) {
            return HtmlTestReport.logo(loader);
        }
    }

    @Test
    void pythonFailuresLinkTheirModulesAndAreHeadedByTheirMessage(@TempDir Path directory) throws Exception {
        // a Python test root holding a package of tests and a top-level test module
        Path pythonTests = directory.resolve("tests");
        Path packaged = pythonTests.resolve("tests/test_app.py");
        Path topLevel = pythonTests.resolve("test_beans.py");
        Path unicode = pythonTests.resolve("tests/test_café.py");
        // package initializers of a package and of its subpackage: a frame of the subpackage's links to its own
        Path parentInitializer = pythonTests.resolve("app/__init__.py");
        Path initializer = pythonTests.resolve("app/tools/__init__.py");
        Files.createDirectories(packaged.getParent());
        Files.createDirectories(initializer.getParent());
        Files.writeString(packaged, "def test_index(): pass");
        Files.writeString(topLevel, "class TestGreeter: pass");
        Files.writeString(unicode, "def test_menu(): pass");
        Files.writeString(parentInitializer, "");
        Files.writeString(initializer, "def load(): pass");
        // an initializer at the root, imported as the top-level module __init__
        Path rootInitializer = pythonTests.resolve("__init__.py");
        // a module with a class of its own name
        Path widget = pythonTests.resolve("pkg/Widget.py");
        Files.createDirectories(widget.getParent());
        Files.writeString(widget, "class Widget: pass");
        Files.writeString(rootInitializer, "def boot(): pass");
        Path report = directory.resolve("report");
        HtmlTestReport html = new HtmlTestReport(report, null, List.of(directory.resolve("src"), pythonTests));
        TestId test = new TestId("[engine:pytest]/[file:tests/test_app.py]/[test:test_index]", "tests.test_app", "test_index", "test_index");

        html.runStarted(new TestRunStarted("run-1", "pytest", TestSelection.all(), Instant.now()));
        html.testStarted(test);
        // the Python failure prints its message alone, with frames of the modules for classes
        html.testFinished(test, new TestOutcome(TestStatus.FAILED, Duration.ofMillis(5),
            new TestFailure("io.micronaut.pyronaut.test.PythonAssertionError", "assert 7 == 6",
                "assert 7 == 6\n\tat tests.test_app.test_index(test_app.py:12)\n\tat test_beans.TestGreeter.test_greeter(test_beans.py:23)"
                    + "\n\tat tests.test_café.test_crème(test_café.py:4)\n\tat app.tools.load(__init__.py:12)"
                    + "\n\tat __init__.boot(__init__.py:2)\n\tat ....x(app.py:1)\n\tat pkg.Widget.Widget.run(Widget.py:12)"
                    + "\n\tat _pytest.python.pytest_pyfunc_call(python.py:166)"),
            null));
        html.runFinished(new TestRunSummary("run-1", 1, 1, 0, 0, Duration.ofMillis(20), false, true));

        String state = Files.readString(report.resolve("state.json"));
        assertTrue(state.contains("\"showType\":false"), state);
        assertTrue(state.contains("\"tests/test_app.py\":\"" + json(packaged) + "\""), state);
        assertTrue(state.contains("\"test_beans.py\":\"" + json(topLevel) + "\""), state);
        assertTrue(state.contains("\"tests/test_café.py\":\"" + json(unicode) + "\""), state);
        assertTrue(state.contains("\"app/tools/__init__.py\":\"" + json(initializer) + "\""), state);
        assertFalse(state.contains("\"app/__init__.py\""), state);
        assertTrue(state.contains("\"__init__.py\":\"" + json(rootInitializer) + "\""), state);
        assertTrue(state.contains("\"pkg/Widget.py\":\"" + json(widget) + "\""), state);
        // a malformed frame in the text is skipped, and the failure still renders
        assertTrue(state.contains("\"showType\":false"), state);
        // a frame of a library is not linked
        assertFalse(state.contains("python.py\":"), state);
    }

    @Test
    void theSourceOfAFrameIsFoundByThePackageOfItsClassOrModule() {
        assertEquals(List.of("example/CalculatorTest.java"), HtmlTestReport.relativeSources("example.CalculatorTest", "CalculatorTest.java"));
        assertEquals(List.of("Calculator.java"), HtmlTestReport.relativeSources("Calculator", "Calculator.java"));
        assertEquals(List.of("tests/test_app.py"), HtmlTestReport.relativeSources("tests.test_app", "test_app.py"));
        assertEquals(List.of("test_beans.py"), HtmlTestReport.relativeSources("test_beans", "test_beans.py"));
        assertEquals(List.of("test_beans.py"), HtmlTestReport.relativeSources("test_beans.TestGreeter", "test_beans.py"));
        assertEquals(List.of("tests/unit/test_app.py"), HtmlTestReport.relativeSources("tests.unit.test_app.TestApp.Nested", "test_app.py"));
        // a package initializer is the module of its package, which a class may follow
        assertEquals(List.of("app/tools/__init__.py", "app/__init__.py"), HtmlTestReport.relativeSources("app.tools", "__init__.py"));
        assertEquals(List.of("app/tools/Loader/__init__.py", "app/tools/__init__.py", "app/__init__.py"),
            HtmlTestReport.relativeSources("app.tools.Loader", "__init__.py"));
        // an initializer at a source root, imported as the top-level module __init__
        assertEquals(List.of("__init__.py"), HtmlTestReport.relativeSources("__init__", "__init__.py"));
        assertEquals(List.of("__init__.py"), HtmlTestReport.relativeSources("__init__.Loader", "__init__.py"));
        // a class named as its module: each segment naming the module, the last first
        assertEquals(List.of("pkg/Widget/Widget.py", "pkg/Widget.py"), HtmlTestReport.relativeSources("pkg.Widget.Widget", "Widget.py"));
        // a malformed owner has no source
        assertEquals(List.of(), HtmlTestReport.relativeSources("...", "app.py"));
        assertEquals(List.of(), HtmlTestReport.relativeSources("app..tools", "__init__.py"));
    }

    private static String json(Path path) {
        return path.toAbsolutePath().normalize().toString().replace("\\", "\\\\");
    }

    @Test
    void stringsAreEscapedForJsonInsideAPage() {
        String json = new Json().beginObject()
            .field("text", "a\"b\\c\n</script><!-- & \u2028 \u0001 \ud800")
            .name("list").beginArray().value(1).value(true).value((String) null).endArray()
            .endObject().toString();
        assertEquals("{\"text\":\"a\\\"b\\\\c\\n\\u003c/script\\u003e\\u003c!-- \\u0026 \\u2028 \\u0001 \\ufffd\",\"list\":[1,true,null]}", json);
    }

    private static void run(HtmlTestReport html, TestSelection selection, boolean complete) {
        html.runStarted(new TestRunStarted("run-1", "junit-platform", selection, Instant.now()));
        html.testStarted(ADDS);
        html.output(ADDS, TestOutput.STDOUT, "</script><b>loud</b>");
        html.testFinished(ADDS, new TestOutcome(TestStatus.PASSED, Duration.ofMillis(3), null, null));
        html.testStarted(FAILS);
        html.testFinished(FAILS, new TestOutcome(TestStatus.FAILED, Duration.ofMillis(5),
            new TestFailure("org.opentest4j.AssertionFailedError", "wrong sum",
                "org.opentest4j.AssertionFailedError: wrong sum\n\tat example.CalculatorTest.fails(CalculatorTest.java:12)\n\tat java.base/java.lang.Thread.run(Thread.java:1583)"),
            null));
        if (selection.everything()) {
            html.testStarted(OTHER);
            html.testFinished(OTHER, new TestOutcome(TestStatus.PASSED, Duration.ofMillis(1), null, null));
        }
        html.runFinished(new TestRunSummary("run-1", selection.everything() ? 2 : 1, 1, 0, 0, Duration.ofMillis(20), false, complete));
    }

    private static String next(LinkedBlockingQueue<String> events, String type) throws InterruptedException {
        while (true) {
            String event = events.poll(10, TimeUnit.SECONDS);
            assertNotNull(event, "no " + type + " event");
            if (event.startsWith("{\"type\":\"" + type + "\"")) {
                return event;
            }
        }
    }

    private static LinkedBlockingQueue<String> listen(HttpClient client, LiveReloadServer server) throws Exception {
        LinkedBlockingQueue<String> received = new LinkedBlockingQueue<>();
        client.newWebSocketBuilder().buildAsync(URI.create("ws://127.0.0.1:" + server.port() + LiveReloadServer.EVENTS_PATH + "?topic=" + HtmlTestReport.TOPIC), new WebSocket.Listener() {
            private final StringBuilder partial = new StringBuilder();

            @Override
            public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
                partial.append(data);
                if (last) {
                    received.add(partial.toString());
                    partial.setLength(0);
                }
                webSocket.request(1);
                return CompletableFuture.completedFuture(null);
            }
        }).get(10, TimeUnit.SECONDS);
        // the subscription is registered once the handshake completed on the server
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (server.subscribers(HtmlTestReport.TOPIC) == 0 && System.nanoTime() < deadline) {
            Thread.onSpinWait();
        }
        return received;
    }
}

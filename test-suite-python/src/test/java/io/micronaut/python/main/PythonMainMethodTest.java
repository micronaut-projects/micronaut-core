package io.micronaut.python.main;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Starts a Python class with a {@code main(args: list[str])} as {@code java <class> args} does, in a process of its own.
 */
class PythonMainMethodTest {

    private static final String LAUNCHED = "example.launch.Launched";
    private static final String ANY_PORT = "-Dmicronaut.server.port=-1";
    private static final String ADDRESS = "Server Running: ";

    @TempDir
    Path directory;

    @Test
    void theArgumentsReachTheMethod() throws Exception {
        Result result = run(LAUNCHED, "echo", "one", "two words");

        assertEquals(0, result.status, result.output);
        assertTrue(result.output.contains("main got 2 arguments: one two words"), result.output);
    }

    @Test
    void aJavaMainMethodMayCallTheOneThatTakesAList() throws Exception {
        Result result = run(CallsTheList.class.getName(), "echo", "one");

        assertEquals(0, result.status, result.output);
        assertTrue(result.output.contains("main got 1 arguments: one"), result.output);
    }

    @Test
    void aMethodWithoutAReturnTypeHintIsStarted() throws Exception {
        Result result = run("example.launch.LaunchedWithoutHint", "one");

        assertEquals(0, result.status, result.output);
        assertTrue(result.output.contains("no hint got one"), result.output);
    }

    /**
     * As development mode does for each version of the application, also after one that failed.
     */
    @Test
    void theMethodRunsAgainInTheSameProcess() throws Exception {
        Result result = run(CallsAgain.class.getName());

        assertEquals(0, result.status, result.output);
        assertEquals(List.of("main got 0 arguments: ", "the application sees []", "main sees [main]",
            "main got 0 arguments: ", "failed: ValueError: the main method failed",
            "main got 0 arguments: ", "the application sees []", "main sees [main]",
            "no hint got one", "result: null"),
            result.output.lines()
                .filter(line -> line.startsWith("main ") || line.startsWith("the application sees") || line.startsWith("failed") || line.startsWith("no hint") || line.startsWith("result"))
                .toList(), result.output);
    }

    @Test
    void theApplicationHasAModuleOfItsOwn() throws Exception {
        Result result = run(LAUNCHED, "application");

        assertEquals(0, result.status, result.output);
        assertTrue(result.output.contains("the application sees []"), result.output);
        assertTrue(result.output.contains("main sees [main]"), result.output);
    }

    @Test
    void sysExitEndsTheProcessWithItsStatus() throws Exception {
        Result result = run(LAUNCHED, "exit", "3");

        assertEquals(3, result.status, result.output);
        assertTrue(result.output.contains("main got 1 arguments: 3"), result.output);
        assertEquals(0, run(LAUNCHED, "exit", "0").status);
        assertEquals(4, run(CallsTheList.class.getName(), "exit", "4").status);
    }

    @Test
    void sysExitWithoutAStatusSucceeds() throws Exception {
        Result result = run(LAUNCHED, "exit-none");

        assertEquals(0, result.status, result.output);
    }

    @Test
    void sysExitEndsAProcessWithAnApplicationLeftOpen() throws Exception {
        Result result = run(LAUNCHED, "leave-open", "5");

        assertEquals(5, result.status, result.output);
        assertTrue(result.output.contains("main leaves the application open"), result.output);
    }

    @Test
    void sysExitWithAMessagePrintsItAndFails() throws Exception {
        Result result = run(LAUNCHED, "exit-message");

        assertEquals(1, result.status, result.output);
        assertTrue(result.output.contains("no such file"), result.output);

        // only an integer is a status
        result = run(LAUNCHED, "exit-float");

        assertEquals(1, result.status, result.output);
        assertTrue(result.output.lines().anyMatch("0.0"::equals), result.output);
    }

    @Test
    void anExceptionFailsTheProcessWithThePythonStackTrace() throws Exception {
        Result result = run(LAUNCHED, "fail");

        assertEquals(1, result.status, result.output);
        assertTrue(result.output.contains("main got 0 arguments"), result.output);
        assertTrue(result.output.contains("the main method failed"), result.output);
        assertTrue(result.output.contains("Launched.py:"), result.output);
    }

    @Test
    void anApplicationOfTheGuideServesAfterItsMainMethodReturned() throws Exception {
        Path log = directory.resolve("server.log");
        Process process = start(log, List.of(ANY_PORT), "micronaut.docs.server.intro.Application");
        try {
            assertServes(process, log);

            // SIGTERM: the context of the main method does not keep the process
            process.destroy();
            assertTrue(process.waitFor(30, TimeUnit.SECONDS), "the process has not ended");
        } finally {
            process.destroyForcibly().waitFor();
        }
    }

    /**
     * As for a main method in Java: its thread ends with the stack trace, and those of the server go on.
     */
    @Test
    void aServerGoesOnAfterAnExceptionInTheMainMethod() throws Exception {
        Path log = directory.resolve("server.log");
        Process process = start(log, List.of(ANY_PORT), LAUNCHED, "serve");
        try {
            String output = awaitOutput(process, log, "Launched.py:");
            assertTrue(output.contains("the main method failed after the start"), output);

            assertServes(process, log);
            assertTrue(process.isAlive());
        } finally {
            process.destroyForcibly().waitFor();
        }
    }

    @Test
    void sysExitEndsAProcessWithARunningServer() throws Exception {
        Path log = directory.resolve("server.log");
        Process process = start(log, List.of(ANY_PORT), LAUNCHED, "serve", "6");
        try {
            assertTrue(process.waitFor(90, TimeUnit.SECONDS), () -> "the process has not ended: " + read(log));
            assertEquals(6, process.exitValue(), read(log));
            assertTrue(read(log).contains(ADDRESS), read(log));
        } finally {
            process.destroyForcibly().waitFor();
        }
    }

    private static void assertServes(Process process, Path log) throws Exception {
        String output = awaitOutput(process, log, ADDRESS);
        URI uri = URI.create(output.substring(output.indexOf(ADDRESS) + ADDRESS.length()).lines().findFirst().orElseThrow().trim());
        try (HttpClient client = HttpClient.newHttpClient()) {
            HttpResponse<String> response = client.send(HttpRequest.newBuilder(uri.resolve("/no-such-route")).build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(404, response.statusCode());
        }
    }

    private static String awaitOutput(Process process, Path log, String expected) throws Exception {
        String output = "";
        for (int i = 0; i < 600 && process.isAlive() && !output.contains(expected); i++) {
            Thread.sleep(100);
            output = Files.readString(log);
        }
        assertTrue(output.contains(expected), output);
        return output;
    }

    private Result run(String... command) throws Exception {
        Path log = Files.createTempFile(directory, "main", ".log");
        Process process = start(log, List.of(), command);
        try {
            assertTrue(process.waitFor(90, TimeUnit.SECONDS), () -> "the process has not ended: " + read(log));
            return new Result(process.exitValue(), read(log));
        } finally {
            process.destroyForcibly().waitFor();
        }
    }

    private static Process start(Path log, List<String> jvmArguments, String... command) throws IOException {
        List<String> line = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString()));
        line.addAll(jvmArguments);
        line.addAll(List.of("-Djpa.enabled=false", "-cp", System.getProperty("java.class.path")));
        line.addAll(List.of(command));
        return new ProcessBuilder(line).redirectErrorStream(true).redirectOutput(log.toFile()).start();
    }

    private static String read(Path log) {
        try {
            return Files.readString(log);
        } catch (IOException e) {
            return e.toString();
        }
    }

    record Result(int status, String output) {
    }

    /**
     * Calls the main methods of Python classes one after the other.
     */
    static final class CallsAgain {

        private CallsAgain() {
        }

        public static void main(String[] args) throws ReflectiveOperationException {
            call(LAUNCHED, "application");
            try {
                call(LAUNCHED, "fail");
            } catch (InvocationTargetException e) {
                System.out.println("failed: " + e.getCause().getMessage());
            }
            call(LAUNCHED, "application");
            System.out.println("result: " + call("example.launch.LaunchedWithoutHint", "one"));
        }

        private static Object call(String type, String argument) throws ReflectiveOperationException {
            return Class.forName(type).getMethod("main", List.class).invoke(null, new ArrayList<>(List.of(argument)));
        }
    }

    /**
     * Calls the method the Python class had before, as an application that wrote its own main class does.
     */
    static final class CallsTheList {

        private CallsTheList() {
        }

        public static void main(String[] args) throws ReflectiveOperationException {
            Class.forName(LAUNCHED).getMethod("main", List.class).invoke(null, new ArrayList<>(List.of(args)));
        }
    }
}

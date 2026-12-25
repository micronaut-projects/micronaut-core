package io.micronaut.dev.python;

import io.micronaut.context.ApplicationContext;
import io.micronaut.dev.DevRuntime;
import io.micronaut.dev.MicronautDevMain;
import io.micronaut.dev.manifest.DevManifest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/**
 * A Python class with a {@code main(args: list[str])} is the main class of development mode, which calls the method
 * again for each generation.
 */
class PythonMainReloadTest {

    private static final String MAIN_VERSION = "python.main.version";

    @TempDir
    Path project;

    @Test
    void eachGenerationRunsTheMainMethodOfItsOwnSources() throws Exception {
        PythonFixture fixture = PythonFixture.create(project);
        writeMain(fixture, "one");
        List<String> classpath = PythonFixture.testClasspath().stream().map(Path::toString).toList();
        Files.write(project.resolve("cp.argfile"), classpath);
        Path manifestFile = project.resolve("dev.properties");
        Files.writeString(manifestFile, """
            micronaut.dev.main-class=app.Application
            micronaut.dev.strategy=restart
            micronaut.dev.patch-in-place=false
            micronaut.dev.reloadable=build/classes
            micronaut.dev.compile-classpath=@cp.argfile
            micronaut.dev.sources.python=src/main/python
            micronaut.dev.sources.java=src/main/java
            micronaut.dev.compile.python.output=build/classes
            micronaut.dev.compile.java.output=build/classes
            """);

        DevRuntime runtime = new MicronautDevMain().launch(DevManifest.load(manifestFile), new String[] {"argument"});
        try {
            ApplicationContext first = runtime.context().orElseThrow();
            assertEquals("one argument", System.getProperty(MAIN_VERSION));
            assertEquals("Hello one", greet(first));

            writeMain(fixture, "two");
            fixture.writeGreeter("two");
            runtime.reload();
            ApplicationContext second = runtime.awaitGeneration(2, Duration.ofMinutes(2));
            assertFalse(first.isRunning());
            assertEquals("two argument", System.getProperty(MAIN_VERSION));
            assertEquals("Hello two", greet(second));
        } finally {
            runtime.close();
            System.clearProperty(MAIN_VERSION);
        }
    }

    private static void writeMain(PythonFixture fixture, String version) throws Exception {
        fixture.writePython("app/application.py", """
            from java.lang import System
            from micronaut.runtime import Micronaut


            class Application:

                @staticmethod
                def main(args: list[str]) -> None:
                    System.setProperty("%s", "%s " + args[0])
                    Micronaut.run(Application)
            """.formatted(MAIN_VERSION, version));
    }

    private static String greet(ApplicationContext context) throws Exception {
        Class<?> type = context.getClassLoader().loadClass("app.PythonGreeter");
        return (String) type.getMethod("greet").invoke(context.getBean(type));
    }
}

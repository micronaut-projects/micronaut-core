package io.micronaut.dev.typescript;

import io.micronaut.dev.DevRuntime;
import io.micronaut.dev.MicronautDevMain;
import io.micronaut.dev.compile.SourceKind;
import io.micronaut.dev.manifest.DevManifest;
import io.micronaut.dev.test.TestRunSummary;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Test mode with a test written in TypeScript against a bean written in TypeScript: the test is a class of JUnit
 * in the class output of the tests, which a change of the application or of the test compiles and runs again.
 */
class TypeScriptTestModeTest {

    private static final Duration TIMEOUT = Duration.ofMinutes(2);

    @TempDir
    Path project;

    @Test
    void aChangeOfTheApplicationOrOfATestCompilesBothAndRunsTheTestsOnANewGeneration() throws Exception {
        TypeScriptFixture fixture = TypeScriptFixture.create(project);
        Path test = writeTest(fixture, "one");
        Path manifest = writeManifest();

        DevRuntime runtime = new MicronautDevMain().launch(DevManifest.load(manifest), new String[0]);
        try {
            // the first run, compiled from a clean checkout: the application, then the test against it
            TestRunSummary first = runtime.lastTestRun().orElseThrow();
            assertEquals(1, runtime.testRuns());
            assertEquals(1, first.passed(), first.toString());
            assertTrue(first.isSuccess(), first.toString());
            assertTrue(Files.exists(project.resolve("build/test-results/TEST-app.GreeterTest.xml")));

            // an edit of the body of the bean under test: the test runs against the new module, and fails
            fixture.writeHello("two");
            runtime.changed(List.of(fixture.hello()), List.of());
            TestRunSummary second = runtime.awaitTestRun(2, TIMEOUT);
            assertEquals(1, second.failed(), second.toString());
            assertEquals(Set.of("app.GreeterTest"), runtime.failedTestClasses());

            // the test follows the bean
            writeTest(fixture, "two");
            runtime.changed(List.of(test), List.of());
            TestRunSummary third = runtime.awaitTestRun(3, TIMEOUT);
            assertTrue(third.isSuccess(), third.toString());
            assertEquals(1, third.passed(), third.toString());
            assertTrue(runtime.failedTestClasses().isEmpty());

            // a test that does not compile runs nothing and is reported
            Files.writeString(test, Files.readString(test).replace("this.greeter.greet(\"Ada\")", "this.greeter.great(\"Ada\")"));
            runtime.changed(List.of(test), List.of());
            assertEquals(3, runtime.testRuns());
            assertEquals(SourceKind.TYPESCRIPT, runtime.lastFailure().orElseThrow().kind());
            assertEquals(test.toRealPath(), runtime.lastFailure().orElseThrow().errors().getFirst().file().toRealPath());

            writeTest(fixture, "two");
            runtime.changed(List.of(test), List.of());
            TestRunSummary fourth = runtime.awaitTestRun(4, TIMEOUT);
            assertTrue(fourth.isSuccess(), fourth.toString());
            assertTrue(runtime.lastFailure().isEmpty());
        } finally {
            runtime.close();
        }
    }

    @Test
    void anEditRunsTheTestsWhoseSourcesReachWhatChanged() throws Exception {
        TypeScriptFixture fixture = TypeScriptFixture.create(project);
        writeTest(fixture, "one");
        // a module of functions, which has no class, and the test of it
        Path clock = fixture.project().resolve("src/main/typescript/app/clock.ts");
        Files.writeString(clock, "export function hour(): number {\n    return 12;\n}\n");
        Path clockTest = fixture.project().resolve("src/test/typescript/app/ClockTest.ts");
        String clockTestSource = """
            import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
            import { Assertions, Test } from "java:org.junit.jupiter.api";
            import { hour } from "./clock";

            @MicronautTest
            export class ClockTest {
                @Test
                tells(): void {
                    Assertions.assertEquals(%s, hour());
                }
            }
            """;
        Files.writeString(clockTest, clockTestSource.formatted("12"));
        Path manifest = writeManifest();

        DevRuntime runtime = new MicronautDevMain().launch(DevManifest.load(manifest), new String[0]);
        try {
            TestRunSummary first = runtime.lastTestRun().orElseThrow();
            assertEquals(2, first.passed(), first.toString());

            // the body of the function changes: no class does, and the one test that imports the module runs
            Files.writeString(clock, "export function hour(): number {\n    return 13;\n}\n");
            runtime.changed(List.of(clock), List.of());
            TestRunSummary second = runtime.awaitTestRun(2, TIMEOUT);
            assertEquals(1, second.failed(), second.toString());
            assertEquals(0, second.passed(), second.toString());
            assertEquals(Set.of("app.ClockTest"), runtime.failedTestClasses());

            // a change of that test runs it alone
            Files.writeString(clockTest, clockTestSource.formatted("13"));
            runtime.changed(List.of(clockTest), List.of());
            TestRunSummary third = runtime.awaitTestRun(3, TIMEOUT);
            assertEquals(1, third.passed(), third.toString());
            assertTrue(third.isSuccess(), third.toString());

            // the bean changes: the test that is handed it runs, and not the test of the function
            fixture.writeHello("two");
            runtime.changed(List.of(fixture.hello()), List.of());
            TestRunSummary fourth = runtime.awaitTestRun(4, TIMEOUT);
            assertEquals(1, fourth.failed(), fourth.toString());
            assertEquals(0, fourth.passed(), fourth.toString());
            assertEquals(Set.of("app.GreeterTest"), runtime.failedTestClasses());

            // a source that no test reaches: no test runs
            Path unused = fixture.project().resolve("src/main/typescript/app/unused.ts");
            Files.writeString(unused, "export const unused = 1;\n");
            runtime.changed(List.of(unused), List.of());
            assertEquals(4, runtime.testRuns());

            // the test that failed follows the bean, and runs alone
            writeTest(fixture, "two");
            runtime.changed(List.of(fixture.project().resolve("src/test/typescript/app/GreeterTest.ts")), List.of());
            TestRunSummary fifth = runtime.awaitTestRun(5, TIMEOUT);
            assertTrue(fifth.isSuccess(), fifth.toString());
            assertEquals(1, fifth.passed(), fifth.toString());
        } finally {
            runtime.close();
        }
    }

    private Path writeManifest() throws Exception {
        Files.write(project.resolve("cp.argfile"), TypeScriptFixture.testClasspath().stream().map(Path::toString).toList());
        Path manifest = project.resolve("dev.properties");
        Files.writeString(manifest, """
            micronaut.dev.mode=test
            micronaut.dev.reloadable=build/classes/typescript,build/classes/java
            micronaut.dev.compile-classpath=@cp.argfile
            micronaut.dev.processor-path=@cp.argfile
            micronaut.dev.sources.typescript=src/main/typescript
            micronaut.dev.sources.java=src/main/java
            micronaut.dev.compile.typescript.output=build/classes/typescript
            micronaut.dev.compile.java.output=build/classes/java
            micronaut.dev.test.sources.typescript=src/test/typescript
            micronaut.dev.test.compile.typescript.output=build/test-classes/typescript
            micronaut.dev.test.reports=build/test-results
            """);
        return manifest;
    }

    private Path writeTest(TypeScriptFixture fixture, String suffix) throws Exception {
        Path file = fixture.project().resolve("src/test/typescript/app/GreeterTest.ts");
        Files.createDirectories(file.getParent());
        Files.writeString(file, """
            import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
            import { Assertions, Test } from "java:org.junit.jupiter.api";
            import { Greeter } from "./hello";

            @MicronautTest
            export class GreeterTest {
                constructor(private readonly greeter: Greeter) {
                }

                @Test
                greets(): void {
                    Assertions.assertEquals("Hello Ada %s", this.greeter.greet("Ada"));
                }
            }
            """.formatted(suffix));
        return file;
    }
}

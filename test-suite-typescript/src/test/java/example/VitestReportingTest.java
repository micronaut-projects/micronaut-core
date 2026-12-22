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
package example;

import io.micronaut.context.typescript.vitest.VitestFailure;
import io.micronaut.context.typescript.vitest.VitestRun;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.platform.engine.TestExecutionResult;
import org.junit.platform.testkit.engine.EngineTestKit;
import org.junit.platform.testkit.engine.Event;
import org.junit.platform.testkit.engine.Events;
import org.opentest4j.AssertionFailedError;
import org.opentest4j.MultipleFailuresError;

import java.time.Duration;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.platform.engine.discovery.DiscoverySelectors.selectClass;

/**
 * Runs the class the build wrote for a test file written against Vitest, and checks what JUnit is told about each
 * of its tests.
 */
class VitestReportingTest {

    @Test
    void theTestsOfAFileReachJUnitAsDynamicTests() {
        Events tests = run("example.greeter_test");

        // a test for each test of Vitest, under the suites it is in, and the factory method that ran the file
        assertEquals(List.of("greets", "greets later", "is given what a test asks for by name", "greets as it did",
            "greets Ada by name", "greets Sam by name", "is called once for each greeting", "is not written yet"), names(tests, "dynamic-test"));
        tests.assertStatistics(statistics -> statistics.succeeded(7).aborted(1).failed(0));
        Event nested = tests.succeeded().stream().filter(event -> event.getTestDescriptor().getDisplayName().equals("is called once for each greeting")).findFirst().orElseThrow();
        assertTrue(nested.getTestDescriptor().getUniqueId().toString().contains("[dynamic-container:#"), nested.getTestDescriptor().getUniqueId().toString());
    }

    @Test
    void theClassOfATestFileHasNoTransactionOfItsOwn() throws ClassNotFoundException {
        // the one method of the class returns while Vitest still runs the tests: a transaction that Micronaut Test
        // begins and ends around the method would be over, and its connection closed, as the tests use it
        for (String file : List.of("example.greeter_test", "example.configured_test")) {
            assertFalse(Class.forName(file).getAnnotation(MicronautTest.class).transactional(), file);
        }
    }

    @Test
    void theFailuresOfAFileReachJUnit() {
        Events tests = run("example.failing.failing_test");

        tests.assertStatistics(statistics -> statistics.succeeded(1).failed(4));
        // a failed assertion says what was expected and what was found, with the difference Vitest prints
        AssertionFailedError compared = assertInstanceOf(AssertionFailedError.class, failure(tests, "compares objects"));
        assertTrue(compared.getMessage().contains("-   \"pages\": 421,") && compared.getMessage().contains("+   \"pages\": 412,"), compared.getMessage());
        assertTrue(compared.isExpectedDefined() && compared.isActualDefined());
        assertTrue(hasFrame(compared, 7), Arrays.toString(compared.getStackTrace()));
        // an error that is no assertion keeps its name, and names the line of the TypeScript source
        VitestFailure thrown = assertInstanceOf(VitestFailure.class, failure(tests, "throws after an await"));
        assertEquals("TypeError", thrown.getName());
        assertEquals("TypeError: thrown by the test", thrown.getMessage());
        assertTrue(hasFrame(thrown, 12), Arrays.toString(thrown.getStackTrace()));
        // an assertion of JUnit is one to JUnit, and is itself the cause, with the frames of Java
        AssertionFailedError junit = assertInstanceOf(AssertionFailedError.class, failure(tests, "fails an assertion of JUnit"));
        assertEquals("one", junit.getExpected().getValue());
        assertEquals("two", junit.getActual().getValue());
        AssertionFailedError cause = assertInstanceOf(AssertionFailedError.class, junit.getCause());
        assertEquals("one", cause.getExpected().getValue());
        // JUnit may prune its own frames: the frames are those of the Java exception, which JavaScript does not have
        assertTrue(Arrays.stream(cause.getStackTrace()).anyMatch(frame -> !frame.getClassName().startsWith("<js>")), Arrays.toString(cause.getStackTrace()));
        // every soft failure of a test is reported
        MultipleFailuresError soft = assertInstanceOf(MultipleFailuresError.class, failure(tests, "fails softly, twice"));
        assertEquals(2, soft.getFailures().size());
    }

    @Test
    void theFailuresOfTheHooksOfASuiteReachJUnit() {
        Events tests = run("example.failing.hooks_test");

        // the test of the suite whose beforeAll failed is skipped, the one of the suite whose afterAll failed passed,
        // and each hook that failed fails a test of its own, named after its suite
        tests.assertStatistics(statistics -> statistics.succeeded(1).aborted(1).failed(2));
        assertEquals("Error: thrown before all", failure(tests, "a suite whose beforeAll throws").getMessage());
        assertEquals("Error: thrown after all", failure(tests, "a suite whose afterAll throws").getMessage());
    }

    @Test
    void aFailureThatNothingHandlesFailsTheFile() {
        Events tests = run("example.failing.unhandled_test");

        // as with Vitest on Node, the tests pass and the file does not: it says so in a test of its own
        tests.assertStatistics(statistics -> statistics.succeeded(4).failed(1));
        MultipleFailuresError unhandled = assertInstanceOf(MultipleFailuresError.class, failure(tests, "/example/failing/unhandled.test.js > Unhandled Errors"));
        assertEquals(List.of("Error: not awaited", "TypeError: thrown by a timer", "Error: left at the end"),
            unhandled.getFailures().stream().map(Throwable::getMessage).toList());
        Throwable notAwaited = unhandled.getFailures().get(0);
        assertTrue(Arrays.stream(notAwaited.getStackTrace())
            .anyMatch(frame -> "example/failing/unhandled.test.ts".equals(frame.getFileName()) && frame.getLineNumber() == 6), Arrays.toString(notAwaited.getStackTrace()));
    }

    @Test
    void eachTestEndsWhenVitestEndsIt() {
        Events tests = run("example.timing_test");

        tests.assertStatistics(statistics -> statistics.succeeded(2));
        Event waitsStarted = event(tests.started(), "waits");
        Event waitsFinished = event(tests.finished(), "waits");
        Event followsStarted = event(tests.started(), "follows");
        // JUnit is told of the test as it runs, and not once the file has, so it times the test
        Duration waited = Duration.between(waitsStarted.getTimestamp(), waitsFinished.getTimestamp());
        assertTrue(waited.toMillis() >= 250, waited.toString());
        assertTrue(!followsStarted.getTimestamp().isBefore(waitsFinished.getTimestamp()));
    }

    @Test
    void testsOfAFileAreSelectedByTheirNames() {
        System.setProperty(VitestRun.NAME_PROPERTY, "^fol+ows$");
        try {
            Events tests = run("example.timing_test");

            tests.assertStatistics(statistics -> statistics.succeeded(1).aborted(1));
            event(tests.succeeded(), "follows");
        } finally {
            System.clearProperty(VitestRun.NAME_PROPERTY);
        }
    }

    private static Event event(Events events, String name) {
        return events.stream().filter(event -> event.getTestDescriptor().getDisplayName().equals(name)).findFirst()
            .orElseThrow(() -> new AssertionError("No event of a test named " + name));
    }

    private static Events run(String className) {
        Class<?> written;
        try {
            // the class is written when the TypeScript sources are compiled, after this one
            written = Class.forName(className);
        } catch (ClassNotFoundException e) {
            // the test files are left out where the build has no node_modules directory with the vitest package
            Assumptions.abort("The test files written against Vitest were not compiled");
            throw new IllegalStateException(e);
        }
        return EngineTestKit.engine("junit-jupiter").selectors(selectClass(written)).execute().testEvents();
    }

    private static List<String> names(Events tests, String segment) {
        return tests.finished().stream()
            .filter(event -> event.getTestDescriptor().getUniqueId().getLastSegment().getType().equals(segment))
            .map(event -> event.getTestDescriptor().getDisplayName())
            .toList();
    }

    private static Throwable failure(Events tests, String name) {
        return tests.failed().stream()
            .filter(event -> event.getTestDescriptor().getDisplayName().equals(name))
            .map(event -> event.getRequiredPayload(TestExecutionResult.class).getThrowable().orElseThrow())
            .findFirst()
            .orElseThrow(() -> new AssertionError("No failed test named " + name));
    }

    private static boolean hasFrame(Throwable failure, int line) {
        return Arrays.stream(failure.getStackTrace())
            .anyMatch(frame -> "example/failing/failing.test.ts".equals(frame.getFileName()) && frame.getLineNumber() == line);
    }
}

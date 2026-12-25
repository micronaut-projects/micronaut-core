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

import example.transactions.TestTransactions;
import io.micronaut.context.typescript.vitest.VitestFailure;
import io.micronaut.context.typescript.vitest.VitestRun;
import io.micronaut.test.annotation.TransactionMode;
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
    void theClassOfATestFileIsTransactionalAsAnyTestIs() throws ClassNotFoundException {
        // each test of Vitest is wrapped by the interceptors that wrap a method of JUnit, which begin a transaction
        // where every method has its own: whatever the file says, its tests do not share one with the factory method
        for (String file : List.of("example.greeter_test", "example.transactional_test", "example.untransactional_test")) {
            MicronautTest written = Class.forName(file).getAnnotation(MicronautTest.class);
            assertEquals(!file.contains("untransactional"), written.transactional(), file);
            assertEquals(TransactionMode.SEPARATE_TRANSACTIONS, written.transactionMode(), file);
        }
    }

    @Test
    void eachTestIsInterceptedWithItsHooks() {
        TestTransactions.ENDED.clear();
        Events tests = run("example.transactional_test");

        tests.assertStatistics(statistics -> statistics.succeeded(11).failed(0).aborted(0));
        assertEquals(List.of("runs in the transaction of its hooks: returned", "has a transaction of its own: returned",
            "begins another when it is tried again: failed", "begins another when it is tried again: returned"),
            TestTransactions.ENDED.stream().filter(ended -> !ended.startsWith("tests()") && !ended.startsWith("keep") && !ended.startsWith("is collected")).toList());
        assertEquals(7, TestTransactions.ENDED.stream().filter(ended -> ended.startsWith("keep") && ended.endsWith("returned")).count());
    }

    @Test
    void anInterceptorIsToldThatATestFailed() {
        TestTransactions.ENDED.clear();
        Events tests = run("example.failing.transactions_test");

        tests.assertStatistics(statistics -> statistics.succeeded(2).failed(5).aborted(1));
        assertEquals(List.of("passes: returned", "fails in its transaction: failed", "fails as it is cleaned up: failed",
            "fails as its hook ends: failed", "passes, and was to fail: failed", "skips itself: returned", "passes after them: returned"),
            TestTransactions.ENDED.stream().filter(ended -> !ended.startsWith("tests()")).toList());
        // the test fails with what it failed with itself, and not with what told the interceptor
        assertEquals("1", assertInstanceOf(AssertionFailedError.class, failure(tests, "fails in its transaction")).getActual().getStringRepresentation());
        assertEquals("Error: thrown after the test", failure(tests, "fails as it is cleaned up").getMessage());
        assertEquals("Error: thrown around the test", failure(tests, "fails as its hook ends").getMessage());
        Throwable notBegun = failure(tests, "cannot begin");
        assertTrue(notBegun.getMessage().contains("The database does not answer"), notBegun.getMessage());
        assertInstanceOf(IllegalStateException.class, notBegun.getCause());
    }

    @Test
    void aFileThatCannotBeImportedSaysWhyWhereTestsAreIntercepted() {
        Events tests = run("example.failing.unloadable_test");

        tests.assertStatistics(statistics -> statistics.succeeded(0).failed(1));
        assertEquals("Error: thrown by the file", failure(tests, "/example/failing/unloadable.test.js").getMessage());
    }

    @Test
    void aFileWhoseRequirementsAreNotMetIsSkipped() {
        Events tests = run("example.unmet_test");

        tests.assertStatistics(statistics -> statistics.started(0).failed(0));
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

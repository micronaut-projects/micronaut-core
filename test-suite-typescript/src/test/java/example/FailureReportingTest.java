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

import org.junit.jupiter.api.Test;
import org.junit.platform.testkit.engine.EngineTestKit;
import org.junit.platform.testkit.engine.Event;
import org.junit.platform.testkit.engine.Events;
import org.opentest4j.AssertionFailedError;

import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.platform.engine.discovery.DiscoverySelectors.selectClass;

/**
 * Runs a test class written in TypeScript whose tests fail, and checks what JUnit is told about each.
 */
class FailureReportingTest {

    @Test
    void failuresOfTypeScriptTestsReachJUnit() throws ClassNotFoundException {
        // the class is compiled from TypeScript after this one, so it is named and not referenced
        Class<?> failing = Class.forName("example.failing.FailingTests");

        Events tests = EngineTestKit.engine("junit-jupiter").selectors(selectClass(failing)).execute().testEvents();

        tests.assertStatistics(statistics -> statistics.started(3).succeeded(1).failed(2));
        // an assertion of JUnit fails the test as it fails a Java test, with what was expected and what was found
        AssertionFailedError assertion = assertInstanceOf(AssertionFailedError.class, failure(tests, "wrongValue"));
        assertEquals("one", assertion.getExpected().getValue());
        assertEquals("two", assertion.getActual().getValue());
        // and names the line of the TypeScript source, among the frames of JUnit (BL18)
        assertTrue(Arrays.stream(assertion.getStackTrace()).anyMatch(frame ->
                "example/failing/FailingTests.ts".equals(frame.getFileName()) && frame.getLineNumber() == 10),
            () -> "No frame of the TypeScript source in " + Arrays.toString(assertion.getStackTrace()));
        // an error thrown after an await fails the test too, and names the line of the TypeScript source
        Throwable thrown = failure(tests, "throwsLater");
        assertEquals("Error: thrown by the test", thrown.getMessage());
        assertTrue(Arrays.stream(thrown.getStackTrace()).anyMatch(frame ->
                "example/failing/FailingTests.ts".equals(frame.getFileName()) && frame.getLineNumber() == 16),
            () -> "No frame of the TypeScript source in " + Arrays.toString(thrown.getStackTrace()));
    }

    @Test
    void aStaticMethodOfATypeScriptTestRunsAfterItsTests() throws ClassNotFoundException {
        Class<?> failing = Class.forName("example.failing.FailingAfterAll");
        Events containers = EngineTestKit.engine("junit-jupiter").selectors(selectClass(failing)).execute().containerEvents();
        // the method ran on the loop of the test, where the static field holds what the test left in it
        Throwable thrown = containers.failed().stream()
            .map(Event::getPayload)
            .map(payload -> payload.map(result -> ((org.junit.platform.engine.TestExecutionResult) result).getThrowable().orElseThrow()).orElseThrow())
            .findFirst()
            .orElseThrow(() -> new AssertionError("The class did not fail"));
        assertEquals("Error: thrown after 1 test", thrown.getMessage());
    }

    private static Throwable failure(Events tests, String method) {
        return tests.failed().stream()
            .filter(event -> event.getTestDescriptor().getDisplayName().startsWith(method))
            .map(Event::getPayload)
            .map(payload -> payload.map(result -> ((org.junit.platform.engine.TestExecutionResult) result).getThrowable().orElseThrow()).orElseThrow())
            .findFirst()
            .orElseThrow(() -> new AssertionError("No failed test named " + method));
    }
}

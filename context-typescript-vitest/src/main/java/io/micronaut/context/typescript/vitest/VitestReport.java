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
package io.micronaut.context.typescript.vitest;

import io.micronaut.core.annotation.Experimental;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Map;

/**
 * What a run of Vitest reported.
 *
 * @param tests The tests, in the order Vitest collected them
 * @param snapshots The snapshot files the run wrote, by their path
 * @param obsolete The snapshots that a test file keeps and none of its tests checked, by the TypeScript source of the
 *     file, where new snapshots are written. Vitest keeps them, and removes them where every snapshot is written again.
 *
 * @since 5.4.0
 */
@Experimental
public record VitestReport(List<Test> tests, Map<String, String> snapshots, Map<String, List<String>> obsolete) {

    /**
     * A report without obsolete snapshots.
     *
     * @param tests The tests, in the order Vitest collected them
     * @param snapshots The snapshot files the run wrote, by their path
     */
    public VitestReport(List<Test> tests, Map<String, String> snapshots) {
        this(tests, snapshots, Map.of());
    }

    /**
     * One test.
     *
     * @param name The name it was given
     * @param suites The names of the suites it is in, outermost first
     * @param state How it ended: {@code pass}, {@code fail}, {@code skip} or {@code todo}
     * @param duration How long it ran, in milliseconds
     * @param failures Why it failed. A test that makes soft assertions may fail for several reasons.
     */
    public record Test(String name, List<String> suites, String state, double duration, List<Failure> failures) {
    }

    /**
     * One reason a test failed.
     *
     * @param name The name of the error, such as {@code AssertionError}
     * @param message Its message
     * @param stack The stack of the error as JavaScript wrote it
     * @param diff The difference Vitest prints between what was expected and what was found
     * @param expected What was expected, as text
     * @param actual What was found, as text
     * @param thrown The Java exception thrown in the test, with its frames and causes, where it was one
     */
    public record Failure(String name, String message, @Nullable String stack, @Nullable String diff, @Nullable String expected, @Nullable String actual,
                          @Nullable Throwable thrown) {

        /**
         * A reason that is no Java exception.
         *
         * @param name The name of the error, such as {@code AssertionError}
         * @param message Its message
         * @param stack The stack of the error as JavaScript wrote it
         * @param diff The difference Vitest prints between what was expected and what was found
         * @param expected What was expected, as text
         * @param actual What was found, as text
         */
        public Failure(String name, String message, @Nullable String stack, @Nullable String diff, @Nullable String expected, @Nullable String actual) {
            this(name, message, stack, diff, expected, actual, null);
        }
    }
}

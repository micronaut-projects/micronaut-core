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

import io.micronaut.context.ApplicationContext;
import io.micronaut.context.typescript.vitest.VitestReport;
import io.micronaut.context.typescript.vitest.VitestRun;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Runs test files written against Vitest one after the other on the one event loop of an application, and checks
 * that what one file puts in the place of a module is not what the next is given.
 */
class MockIsolationTest {

    private static final String MOCKED = "/example/mocking/reserved.test.js";
    private static final String UNMOCKED = "/example/mocking/unmocked.test.js";
    private static final String PARTLY = "/example/mocking/partly.test.js";

    @Test
    void whatAFileMocksIsTakenAwayOnceItHasRun() {
        assumeCompiled();
        try (ApplicationContext context = ApplicationContext.run(Map.of("micronaut.typescript.event-loops", 1))) {
            assertPassed(VitestRun.report(context, List.of(MOCKED)));
            assertPassed(VitestRun.report(context, List.of(UNMOCKED)));
            // and the module that stood in, which the loop keeps, is given what another file mocks it with
            assertPassed(VitestRun.report(context, List.of(MOCKED)));
            assertPassed(VitestRun.report(context, List.of(UNMOCKED)));
        }
    }

    @Test
    void theNamesAFactoryLeftOutAreThereForTheFilesThatRunNext() {
        assumeCompiled();
        try (ApplicationContext context = ApplicationContext.run(Map.of("micronaut.typescript.event-loops", 1))) {
            // the module that stands in, which the loop keeps, has every name of the module itself
            assertPassed(VitestRun.report(context, List.of(PARTLY)));
            assertPassed(VitestRun.report(context, List.of(UNMOCKED)));
            assertPassed(VitestRun.report(context, List.of(MOCKED)));
        }
    }

    @Test
    void runsOnOneLoopRunOneAfterTheOther() {
        assumeCompiled();
        try (ApplicationContext context = ApplicationContext.run(Map.of("micronaut.typescript.event-loops", 1))) {
            List<CompletableFuture<VitestReport>> runs = List.of(UNMOCKED, MOCKED, UNMOCKED, MOCKED).stream()
                .map(module -> CompletableFuture.supplyAsync(() -> VitestRun.report(context, List.of(module))))
                .toList();
            for (CompletableFuture<VitestReport> run : runs) {
                assertPassed(run.join());
            }
        }
    }

    private static void assertPassed(VitestReport report) {
        assertEquals(List.of("pass"), report.tests().stream().map(VitestReport.Test::state).toList(), report::toString);
    }

    private static void assumeCompiled() {
        try {
            // the class is written when the TypeScript sources are compiled, after this one
            Class.forName("example.mocking.reserved_test");
        } catch (ClassNotFoundException e) {
            // the test files are left out where the build has no node_modules directory with the vitest package
            Assumptions.abort("The test files written against Vitest were not compiled");
        }
    }
}

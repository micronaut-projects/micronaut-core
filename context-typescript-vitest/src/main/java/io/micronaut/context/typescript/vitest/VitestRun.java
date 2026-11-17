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

import io.micronaut.context.ApplicationContext;
import io.micronaut.context.polyglot.PolyglotValueConverter;
import io.micronaut.context.typescript.JsBeanHolder;
import io.micronaut.context.typescript.JsEventLoop;
import io.micronaut.context.typescript.JsRuntime;
import io.micronaut.core.annotation.Experimental;
import org.graalvm.polyglot.Value;
import org.graalvm.polyglot.proxy.ProxyArray;
import org.graalvm.polyglot.proxy.ProxyExecutable;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DynamicContainer;
import org.junit.jupiter.api.DynamicNode;
import org.junit.jupiter.api.DynamicTest;
import org.opentest4j.AssertionFailedError;
import org.opentest4j.MultipleFailuresError;
import org.opentest4j.TestAbortedException;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletionException;
import java.util.function.Function;
import java.util.stream.Stream;

/**
 * Runs test files written against Vitest inside an application: on one event loop of its TypeScript run time, with
 * the {@code vitest} package the application has, and with the beans of its context for the tests that ask for them.
 *
 * <p>The files are run by Vitest's own runner, which collects the tests of a file as it imports it. So the tests
 * are known only once the run is over, and JUnit is handed them as dynamic tests: a container for each suite, and for
 * each test one that ends as the test ended.</p>
 */
@Experimental
public final class VitestRun {

    private static final String DRIVER_MODULE = "/micronaut-vitest/driver.js";
    private static final String DRIVER = "Driver";

    private VitestRun() {
    }

    /**
     * Runs one test file and returns its tests for JUnit, as a method marked {@code @TestFactory} returns them.
     *
     * @param context The application the tests run in
     * @param module The absolute path of the module the compiler emitted for the test file
     * @return A container for each suite of the file, and a test for each test
     */
    public static Stream<DynamicNode> run(ApplicationContext context, String module) {
        JsRuntime runtime = context.getBean(JsRuntime.class);
        Suite root = new Suite("");
        for (VitestReport.Test test : report(context, List.of(module)).tests()) {
            Suite suite = root;
            for (String name : test.suites()) {
                Suite inner = suite.suites.get(name);
                if (inner == null) {
                    inner = new Suite(name);
                    suite.suites.put(name, inner);
                    suite.nodes.add(inner);
                }
                suite = inner;
            }
            suite.nodes.add(DynamicTest.dynamicTest(test.name(), () -> end(runtime, test)));
        }
        return root.children().stream();
    }

    /**
     * Runs test files and returns what Vitest reported.
     *
     * @param context The application the tests run in
     * @param modules The absolute paths of the modules the compiler emitted for the test files
     * @return The tests and the snapshot files that were written
     */
    public static VitestReport report(ApplicationContext context, List<String> modules) {
        JsRuntime runtime = context.getBean(JsRuntime.class);
        // a run stays on one loop: the tests of a file share the variables of its module
        JsEventLoop loop = runtime.group().next();
        ProxyExecutable beans = arguments -> bean(context, loop, arguments[0]);
        PolyglotValueConverter<VitestReport> read = VitestRun::read;
        try {
            return loop.submit(() -> {
                Value driver = loop.exported(DRIVER_MODULE, DRIVER);
                return loop.toCompletableFuture(driver.invokeMember("run", ProxyArray.fromList(new ArrayList<Object>(modules)), beans), read);
            }).thenCompose(Function.identity()).join();
        } catch (CompletionException e) {
            if (e.getCause() instanceof RuntimeException failure) {
                throw failure;
            }
            throw e;
        }
    }

    // What `inject` of micronaut/test returns: the JavaScript object a bean written in TypeScript has on the loop of
    // the run, or a Java bean by its type
    private static Object bean(ApplicationContext context, JsEventLoop loop, Value type) {
        if (type.isHostObject() && type.asHostObject() instanceof Class<?> javaType) {
            return context.getBean(javaType);
        }
        // The class is its Java type where Java takes a class. Only the bean that is asked for is created: an
        // application may have beans that cannot be created by themselves, such as an interceptor for each target.
        Class<?> generated;
        try {
            generated = type.as(Class.class);
        } catch (ClassCastException | IllegalStateException | org.graalvm.polyglot.PolyglotException e) {
            generated = null;
        }
        if (generated != null && JsBeanHolder.class.isAssignableFrom(generated) && context.getBean(generated) instanceof JsBeanHolder holder) {
            return holder.micronautJsBean().instance(loop);
        }
        throw new IllegalArgumentException("The application has no bean of the class " + (type.hasMember("name") ? type.getMember("name") : type));
    }

    // Reads the report of the driver, on the loop that ran the tests
    private static VitestReport read(Value report) {
        List<VitestReport.Test> tests = new ArrayList<>();
        Value reported = report.getMember("tests");
        for (long i = 0; i < reported.getArraySize(); i++) {
            Value test = reported.getArrayElement(i);
            List<String> suites = new ArrayList<>();
            Value path = test.getMember("suites");
            for (long j = 0; j < path.getArraySize(); j++) {
                suites.add(path.getArrayElement(j).asString());
            }
            List<VitestReport.Failure> failures = new ArrayList<>();
            Value errors = test.getMember("errors");
            for (long j = 0; j < errors.getArraySize(); j++) {
                Value error = errors.getArrayElement(j);
                String name = text(error, "name");
                String message = text(error, "message");
                failures.add(new VitestReport.Failure(name == null ? "Error" : name, message == null ? "" : message,
                    text(error, "stack"), text(error, "diff"), text(error, "expected"), text(error, "actual")));
            }
            Value duration = test.getMember("duration");
            String state = text(test, "state");
            tests.add(new VitestReport.Test(test.getMember("name").asString(), List.copyOf(suites), state == null ? "skip" : state,
                duration != null && duration.isNumber() ? duration.asDouble() : 0, List.copyOf(failures)));
        }
        Map<String, String> snapshots = new LinkedHashMap<>();
        Value files = report.getMember("snapshots");
        for (String path : files.getMemberKeys()) {
            snapshots.put(path, files.getMember(path).asString());
        }
        return new VitestReport(List.copyOf(tests), snapshots);
    }

    private static @Nullable String text(Value object, String member) {
        Value value = object.getMember(member);
        return value == null || value.isNull() || !value.isString() ? null : value.asString();
    }

    // Ends a dynamic test the way the test of Vitest ended
    private static void end(JsRuntime runtime, VitestReport.Test test) {
        switch (test.state()) {
            case "pass" -> {
            }
            case "fail" -> {
                List<Throwable> failures = new ArrayList<>();
                for (VitestReport.Failure failure : test.failures()) {
                    failures.add(failure(runtime, failure));
                }
                if (failures.isEmpty()) {
                    throw new AssertionFailedError("The test failed, and Vitest gave no reason");
                }
                if (failures.size() > 1) {
                    throw new MultipleFailuresError(null, failures);
                }
                if (failures.get(0) instanceof Error error) {
                    throw error;
                }
                throw (RuntimeException) failures.get(0);
            }
            default -> throw new TestAbortedException("Vitest did not run the test: " + test.state());
        }
    }

    // A failure of Vitest as what JUnit and an editor expect: a failed assertion with what was expected and found,
    // where Vitest says both, and the frames of the TypeScript source
    private static Throwable failure(JsRuntime runtime, VitestReport.Failure failure) {
        String message = failure.diff() == null ? failure.message() : failure.message() + "\n\n" + failure.diff();
        Throwable thrown;
        if (failure.name().equals("AssertionError")) {
            thrown = failure.expected() != null || failure.actual() != null
                ? new AssertionFailedError(message, failure.expected(), failure.actual())
                : new AssertionFailedError(message);
        } else {
            thrown = new VitestFailure(failure.name(), message);
        }
        thrown.setStackTrace(failure.stack() == null ? new StackTraceElement[0] : runtime.stackTrace(failure.stack()));
        return thrown;
    }


    // The tests and suites of one suite, in the order they were reported
    private static final class Suite {
        private final String name;
        private final Map<String, Suite> suites = new LinkedHashMap<>();
        // the tests, and the suites inside this one where their first test was reported
        private final List<Object> nodes = new ArrayList<>();

        Suite(String name) {
            this.name = name;
        }

        List<DynamicNode> children() {
            List<DynamicNode> children = new ArrayList<>();
            for (Object node : nodes) {
                children.add(node instanceof Suite suite ? DynamicContainer.dynamicContainer(suite.name, suite.children()) : (DynamicNode) node);
            }
            return children;
        }
    }
}

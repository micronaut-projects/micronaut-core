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
import io.micronaut.context.typescript.JsConversions;
import io.micronaut.context.typescript.JsEventLoop;
import io.micronaut.context.typescript.JsModuleFileSystem;
import io.micronaut.context.typescript.JsRuntime;
import io.micronaut.core.annotation.Experimental;
import io.micronaut.core.propagation.PropagatedContext;
import org.graalvm.polyglot.Value;
import org.graalvm.polyglot.proxy.ProxyArray;
import org.graalvm.polyglot.proxy.ProxyExecutable;
import org.graalvm.polyglot.proxy.ProxyObject;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DynamicContainer;
import org.junit.jupiter.api.DynamicNode;
import org.junit.jupiter.api.DynamicTest;
import org.opentest4j.AssertionFailedError;
import org.opentest4j.MultipleFailuresError;
import org.opentest4j.TestAbortedException;
import org.opentest4j.ValueWrapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;
import java.util.stream.Stream;

/**
 * Runs test files written against Vitest inside an application: on one event loop of its TypeScript run time, with
 * the {@code vitest} package the application has, and with the beans of its context for the tests that ask for them.
 *
 * <p>The files are run by Vitest's own runner, which collects the tests of a file as it imports it. So the tests
 * are known once the file is collected, and JUnit is handed them as dynamic tests: a container for each suite, and for
 * each test one that ends when and as the test of Vitest ends, so that JUnit times each test.</p>
 *
 * <p>Where Micronaut Test is on the class path, its interceptors of a test method wrap each test of Vitest with its
 * hooks, as they wrap a method of JUnit: the test runs in the transaction that Micronaut Data begins for it, which is
 * rolled back as the test ends.</p>
 *
 * @since 5.4.0
 */
@Experimental
public final class VitestRun {

    /**
     * The system property that names the directory of the TypeScript sources of the tests, where a snapshot file is
     * kept beside the test file it is for. Without it, the snapshots of a run are kept in memory and every one of
     * them is new.
     */
    public static final String SNAPSHOTS_PROPERTY = "micronaut.typescript.vitest.snapshots";

    /**
     * The system property that says how snapshots are updated: {@code new}, {@code all} or {@code none}. Without
     * it, {@code none} where the environment variable {@code CI} is set, as Vitest does, and {@code new} otherwise.
     */
    public static final String UPDATE_PROPERTY = "micronaut.typescript.vitest.update";

    /**
     * The system property that selects tests by their names, as {@code vitest -t} does: a regular expression that is
     * looked for in the names of the suites of a test and its own, with spaces between them. The other tests of a file
     * are skipped.
     */
    public static final String NAME_PROPERTY = "micronaut.typescript.vitest.name";

    /**
     * The system property that says how long JUnit waits for a run of Vitest, and for each of its tests, before it
     * fails them: a number of seconds, or an ISO-8601 duration such as {@code PT30M}. Without it, ten minutes. Vitest
     * itself times out a test or a hook that does not end; this is for a run whose event loop does not answer.
     */
    public static final String TIMEOUT_PROPERTY = "micronaut.typescript.vitest.timeout";

    private static final Logger LOG = LoggerFactory.getLogger(VitestRun.class);
    private static final Duration DEFAULT_TIMEOUT = Duration.ofMinutes(10);
    private static final String DRIVER_MODULE = "/micronaut-vitest/driver.js";
    private static final String DRIVER = "Driver";
    private static final String CONTEXT_NAME_PREFIX = "vitest ";
    private static final String UPDATE_NEW = "new";
    private static final String UPDATE_NONE = "none";
    private static final Set<String> UPDATES = Set.of(UPDATE_NEW, "all", UPDATE_NONE);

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
        // what Vitest says of each test as it ends it, by the id of the test, and of the tests of the file once it
        // has collected them
        Results results = new Results();
        CompletableFuture<List<Collected>> collected = new CompletableFuture<>();
        Map<String, Object> events = new HashMap<>();
        events.put("collected", (ProxyExecutable) arguments -> {
            collected.complete(readCollected(arguments[0]));
            return null;
        });
        events.put("finished", (ProxyExecutable) arguments -> {
            results.of(text(arguments[0], "id")).complete(readTest(arguments[0]));
            return null;
        });
        JsEventLoop loop = runtime.group().isolated(CONTEXT_NAME_PREFIX + module);
        CompletableFuture<Reported> run;
        try {
            run = start(context, loop, List.of(module), snapshotDirectory(), updateMode(), ProxyObject.fromMap(events), VitestRun::readReported);
        } catch (RuntimeException | Error e) {
            loop.close();
            throw e;
        }
        run.whenComplete((reported, failure) -> {
            // close the isolated context off the loop thread so GraalJS finishes unwinding the Promise callback first
            Thread.startVirtualThread(loop::close);
            if (failure != null) {
                collected.completeExceptionally(failure);
                results.fail(failure);
                return;
            }
            // a test Vitest did not run, as one that is skipped, is ended by the report of the run
            results.end(reported.ids());
            collected.complete(List.of());
            // as Vitest says of them on Node, without failing a test: the file is written again only where every snapshot is
            reported.report().obsolete().forEach((file, keys) -> LOG.warn("{} keeps snapshots that none of its tests checked: {}. Set the system property {} "
                + "to all to remove them", file, keys, UPDATE_PROPERTY));
        });
        Suite root = new Suite("");
        for (Collected test : join(collected, loop)) {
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
            CompletableFuture<VitestReport.Test> result = results.of(test.id());
            suite.nodes.add(DynamicTest.dynamicTest(test.name(), () -> end(runtime, join(result, loop))));
        }
        // and once the tests have ended, what failed the file as a whole, which no test was collected for: a file that
        // cannot be imported, snapshots that no test checked where none may be written
        Stream<DynamicNode> file = Stream.of(run).flatMap(ended -> join(ended, loop).file().stream()
            .map(test -> DynamicTest.dynamicTest(test.name(), () -> end(runtime, test))));
        return Stream.concat(root.children().stream(), file).onClose(loop::close);
    }

    // Waits for what the loop gives, for as long as the build lets a run take: Vitest times out a test and a hook that
    // do not end, and this a run whose promise does not settle, as one whose loop is kept busy
    private static <T> T join(CompletableFuture<T> future, JsEventLoop loop) {
        Duration timeout = timeout();
        try {
            return future.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (ExecutionException | CompletionException e) {
            if (e.getCause() instanceof RuntimeException failure) {
                throw failure;
            }
            if (e.getCause() instanceof Error error) {
                throw error;
            }
            throw new CompletionException(e.getCause());
        } catch (TimeoutException e) {
            loop.cancel();
            throw new VitestFailure("TimeoutError", "Vitest did not end the run within " + timeout + ". Set the system property " + TIMEOUT_PROPERTY
                + " to wait longer");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            loop.cancel();
            throw new CompletionException(e);
        }
    }

    // How long a run may take, as the system property says: an ISO-8601 duration such as PT30M, or a number of seconds
    private static Duration timeout() {
        String timeout = System.getProperty(TIMEOUT_PROPERTY);
        if (timeout == null || timeout.isBlank()) {
            return DEFAULT_TIMEOUT;
        }
        String value = timeout.trim();
        try {
            return value.chars().allMatch(Character::isDigit) ? Duration.ofSeconds(Long.parseLong(value)) : Duration.parse(value);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("The system property " + TIMEOUT_PROPERTY + " is [" + timeout + "]: a number of seconds or an ISO-8601 duration, such as PT30M", e);
        }
    }

    /**
     * Runs test files and returns what Vitest reported.
     *
     * @param context The application the tests run in
     * @param modules The absolute paths of the modules the compiler emitted for the test files
     * @return The tests and the snapshot files that were written
     */
    public static VitestReport report(ApplicationContext context, List<String> modules) {
        return report(context, modules, null, UPDATE_NEW);
    }

    /**
     * Runs test files and returns what Vitest reported, with the snapshot files of a directory.
     *
     * @param context The application the tests run in
     * @param modules The absolute paths of the modules the compiler emitted for the test files
     * @param snapshots The directory of the TypeScript sources of the tests, where a snapshot file is read and
     *     written beside the test file it is for, or {@code null} to keep the snapshot files of the run in memory
     * @param update What Vitest does with a snapshot: {@code new} writes those that are missing, {@code all} writes
     *     every snapshot again, and {@code none} writes none, so that a missing snapshot fails its test
     * @return The tests and the snapshot files that were written
     */
    public static VitestReport report(ApplicationContext context, List<String> modules, @Nullable Path snapshots, String update) {
        if (!UPDATES.contains(update)) {
            throw new IllegalArgumentException("Snapshots are updated by [" + update + "]: Vitest knows " + UPDATES);
        }
        if (modules.isEmpty()) {
            return new VitestReport(List.of(), Map.of(), Map.of());
        }
        JsRuntime runtime = context.getBean(JsRuntime.class);
        if (modules.size() == 1) {
            JsEventLoop loop = runtime.group().isolated(CONTEXT_NAME_PREFIX + modules.get(0));
            try {
                return join(start(context, loop, modules, snapshots, update, null, VitestRun::read), loop);
            } finally {
                loop.close();
            }
        }
        List<VitestReport.Test> allTests = new ArrayList<>();
        Map<String, String> allSnapshots = new LinkedHashMap<>();
        Map<String, List<String>> allObsolete = new LinkedHashMap<>();
        for (String module : modules) {
            JsEventLoop loop = runtime.group().isolated(CONTEXT_NAME_PREFIX + module);
            try {
                VitestReport each = join(start(context, loop, List.of(module), snapshots, update, null, VitestRun::read), loop);
                allTests.addAll(each.tests());
                allSnapshots.putAll(each.snapshots());
                allObsolete.putAll(each.obsolete());
            } finally {
                loop.close();
            }
        }
        return new VitestReport(List.copyOf(allTests), Map.copyOf(allSnapshots), Map.copyOf(allObsolete));
    }

    // Starts a run on an isolated loop of the runtime, which tells the events of the run as they happen where it is given them
    private static <T> CompletableFuture<T> start(ApplicationContext context, JsEventLoop loop, List<String> modules, @Nullable Path snapshots, String update,
                                                  @Nullable ProxyObject events, PolyglotValueConverter<T> read) {
        if (!UPDATES.contains(update)) {
            throw new IllegalArgumentException("Snapshots are updated by [" + update + "]: Vitest knows " + UPDATES);
        }
        JsRuntime runtime = context.getBean(JsRuntime.class);
        ProxyExecutable beans = arguments -> bean(context, loop, arguments[0]);
        ProxyObject store = snapshotStore(snapshots, update);
        String name = System.getProperty(NAME_PROPERTY);
        ProxyObject standIns = standIns(runtime.moduleFileSystem());
        // what nothing catches as the files run, which the driver fails them with: the loop is one of the run alone
        Queue<Throwable> failed = new ConcurrentLinkedQueue<>();
        loop.onUncaughtError(failed::add);
        ProxyExecutable uncaught = arguments -> {
            List<@Nullable Object> errors = new ArrayList<>();
            for (Throwable error = failed.poll(); error != null; error = failed.poll()) {
                errors.add(JsConversions.toJs(loop, error));
            }
            return ProxyArray.fromList(errors);
        };
        ProxyExecutable intercept = context.findBean(VitestInterception.class).map(interception -> interception.on(loop)).orElse(null);
        // without the propagated context of the caller, which may be the transaction of the method that starts the run
        // and does not wait for it
        return PropagatedContext.empty().propagate(() -> loop.submit(() -> {
            Value driver = loop.exported(DRIVER_MODULE, DRIVER);
            return loop.toCompletableFuture(driver.invokeMember("run", ProxyArray.fromList(new ArrayList<Object>(modules)), beans, store, events, name, standIns, uncaught, intercept), read);
        })).thenCompose(Function.identity());
    }

    // What vi.mock puts a module in the place of another through: the module file system finds the module an import
    // names, gives the event loop that asks what stands in for a module, and the module itself by another path
    private static ProxyObject standIns(JsModuleFileSystem modules) {
        Map<String, Object> standIns = new HashMap<>();
        standIns.put("resolve", (ProxyExecutable) arguments -> modules.resolve(arguments[0].asString(), arguments[1].asString()));
        standIns.put("actual", (ProxyExecutable) arguments -> modules.actual(arguments[0].asString()));
        standIns.put("standIn", (ProxyExecutable) arguments -> {
            modules.standIn(arguments[0].asString(), arguments[1].asString());
            return null;
        });
        standIns.put("remove", (ProxyExecutable) arguments -> {
            modules.removeStandIn(arguments[0].asString());
            return null;
        });
        return ProxyObject.fromMap(standIns);
    }

    // What the driver reads and writes snapshot files through: the update mode, and where there is a directory, the
    // functions that read, write and remove a file of it by the path of the module system
    private static ProxyObject snapshotStore(@Nullable Path directory, String update) {
        Map<String, Object> store = new HashMap<>();
        store.put("update", update);
        if (directory != null) {
            Path root = directory.toAbsolutePath().normalize();
            store.put("read", (ProxyExecutable) arguments -> {
                Path file = snapshotFile(root, arguments[0].asString());
                try {
                    return Files.isRegularFile(file) ? Files.readString(file) : null;
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            });
            store.put("write", (ProxyExecutable) arguments -> {
                Path file = snapshotFile(root, arguments[0].asString());
                try {
                    Files.createDirectories(file.getParent());
                    Files.writeString(file, arguments[1].asString());
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
                return null;
            });
            store.put("remove", (ProxyExecutable) arguments -> {
                try {
                    Files.deleteIfExists(snapshotFile(root, arguments[0].asString()));
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
                return null;
            });
        }
        return ProxyObject.fromMap(store);
    }

    // The file of the directory of the test sources at a path of the module system, which starts at its root
    private static Path snapshotFile(Path root, String path) {
        Path file = root.resolve(path.startsWith("/") ? path.substring(1) : path).normalize();
        if (!file.startsWith(root)) {
            throw new IllegalArgumentException("The snapshot file [" + path + "] is outside the directory of the test sources");
        }
        return file;
    }

    // The directory of the snapshot files a run of the build names, or none
    private static @Nullable Path snapshotDirectory() {
        String directory = System.getProperty(SNAPSHOTS_PROPERTY);
        return directory == null || directory.isBlank() ? null : Path.of(directory);
    }

    // How snapshots are updated: as the build says, and otherwise as Vitest does, which writes none on a server of
    // continuous integration, so that a snapshot that was not kept fails there
    private static String updateMode() {
        String update = System.getProperty(UPDATE_PROPERTY);
        if (update != null && !update.isBlank()) {
            return update;
        }
        String ci = System.getenv("CI");
        return ci != null && !ci.isBlank() && !"false".equals(ci) ? UPDATE_NONE : UPDATE_NEW;
    }

    // What `inject` of micronaut/test returns:the JavaScript object a bean written in TypeScript has on the loop of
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
            return holder.micronautJsBean().on(loop);
        }
        if (generated != null && generated.isInterface()) {
            // An abstract class whose methods the framework implements is an interface to Java: what the
            // configuration is bound to, or an AI service. Its bean is a Java object, and there is none in TypeScript.
            return context.getBean(generated);
        }
        throw new IllegalArgumentException("The application has no bean of the class " + (type.hasMember("name") ? type.getMember("name") : type));
    }

    // Reads the report of the driver with the id of each test Vitest collected, on the loop that ran the tests
    private static Reported readReported(Value report) {
        Map<String, VitestReport.Test> ids = new LinkedHashMap<>();
        List<VitestReport.Test> file = new ArrayList<>();
        Value reported = report.getMember("tests");
        List<VitestReport.Test> tests = new ArrayList<>();
        for (long i = 0; i < reported.getArraySize(); i++) {
            Value value = reported.getArrayElement(i);
            VitestReport.Test test = readTest(value);
            tests.add(test);
            String id = text(value, "id");
            if (id != null) {
                ids.put(id, test);
            } else {
                file.add(test);
            }
        }
        return new Reported(read(report, List.copyOf(tests)), ids, List.copyOf(file));
    }

    // The tests of a file as Vitest collected them, before it runs them
    private static List<Collected> readCollected(Value tests) {
        List<Collected> collected = new ArrayList<>();
        for (long i = 0; i < tests.getArraySize(); i++) {
            Value test = tests.getArrayElement(i);
            String id = text(test, "id");
            collected.add(new Collected(id == null ? "" : id, test.getMember("name").asString(), suites(test)));
        }
        return collected;
    }

    private static List<String> suites(Value test) {
        List<String> suites = new ArrayList<>();
        Value path = test.getMember("suites");
        for (long j = 0; j < path.getArraySize(); j++) {
            suites.add(path.getArrayElement(j).asString());
        }
        return List.copyOf(suites);
    }

    // What the driver says of one test
    private static VitestReport.Test readTest(Value test) {
        List<VitestReport.Failure> failures = new ArrayList<>();
        Value errors = test.getMember("errors");
        for (long j = 0; j < errors.getArraySize(); j++) {
            Value error = errors.getArrayElement(j);
            String name = text(error, "name");
            String message = text(error, "message");
            Value java = error.getMember("java");
            Throwable thrown = java != null && java.isHostObject() && java.asHostObject() instanceof Throwable exception ? exception : null;
            failures.add(new VitestReport.Failure(name == null ? "Error" : name, message == null ? "" : message,
                text(error, "stack"), text(error, "diff"), text(error, "expected"), text(error, "actual"), thrown));
        }
        Value duration = test.getMember("duration");
        String state = text(test, "state");
        return new VitestReport.Test(test.getMember("name").asString(), suites(test), state == null ? "skip" : state,
            duration != null && duration.isNumber() ? duration.asDouble() : 0, List.copyOf(failures));
    }

    // Reads the report of the driver, on the loop that ran the tests
    private static VitestReport read(Value report) {
        List<VitestReport.Test> tests = new ArrayList<>();
        Value reported = report.getMember("tests");
        for (long i = 0; i < reported.getArraySize(); i++) {
            tests.add(readTest(reported.getArrayElement(i)));
        }
        return read(report, List.copyOf(tests));
    }

    private static VitestReport read(Value report, List<VitestReport.Test> tests) {
        Map<String, String> snapshots = new LinkedHashMap<>();
        Value files = report.getMember("snapshots");
        for (String path : files.getMemberKeys()) {
            snapshots.put(path, files.getMember(path).asString());
        }
        Map<String, List<String>> obsolete = new LinkedHashMap<>();
        Value unchecked = report.getMember("obsolete");
        for (String path : unchecked.getMemberKeys()) {
            Value keys = unchecked.getMember(path);
            List<String> names = new ArrayList<>();
            for (long i = 0; i < keys.getArraySize(); i++) {
                names.add(keys.getArrayElement(i).asString());
            }
            obsolete.put(path, List.copyOf(names));
        }
        return new VitestReport(tests, snapshots, obsolete);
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
        if (failure.thrown() instanceof AssertionFailedError assertion) {
            // an assertion of JUnit, as a test written in Java fails with it: the assertion itself is the cause, with
            // the frames of Java
            thrown = assertion.isExpectedDefined() || assertion.isActualDefined()
                ? new AssertionFailedError(assertion.getMessage(), valueOf(assertion.getExpected()), valueOf(assertion.getActual()), assertion)
                : new AssertionFailedError(assertion.getMessage(), assertion);
        } else if (failure.name().equals("AssertionError")) {
            thrown = failure.expected() != null || failure.actual() != null
                ? new AssertionFailedError(message, failure.expected(), failure.actual())
                : new AssertionFailedError(message);
        } else {
            // a Java exception is the cause, with its own frames and causes, of the failure that names the frames of
            // the TypeScript source
            thrown = new VitestFailure(failure.name(), message, failure.thrown());
        }
        thrown.setStackTrace(failure.stack() == null ? new StackTraceElement[0] : runtime.stackTrace(failure.stack()));
        return thrown;
    }

    private static @Nullable Object valueOf(@Nullable ValueWrapper value) {
        return value == null ? null : value.getValue();
    }


    // A test as Vitest collected it: its id, which names it in the events of the run, its name and its suites
    private record Collected(String id, String name, List<String> suites) {
    }

    // The report of a run, with the tests of it that Vitest collected by their id, and what failed the file as a whole
    private record Reported(VitestReport report, Map<String, VitestReport.Test> ids, List<VitestReport.Test> file) {
    }

    // What Vitest says of each test of a run, by the id of the test. The loop gives the result of a test as the test
    // ends and JUnit asks for it once the tests are collected, in either order, and the run may end before JUnit has
    // asked: so each result is tied to the end of the run when it is first asked for, and one that is asked for after
    // the run ended is answered at once.
    static final class Results {
        private final Map<String, CompletableFuture<VitestReport.Test>> results = new ConcurrentHashMap<>();
        private final CompletableFuture<Map<String, VitestReport.Test>> ended = new CompletableFuture<>();

        CompletableFuture<VitestReport.Test> of(@Nullable String id) {
            String key = id == null ? "" : id;
            CompletableFuture<VitestReport.Test> result = results.get(key);
            if (result != null) {
                return result;
            }
            CompletableFuture<VitestReport.Test> created = new CompletableFuture<>();
            result = results.putIfAbsent(key, created);
            if (result != null) {
                return result;
            }
            // has no effect on a test that ended before the run did
            ended.whenComplete((reported, failure) -> {
                VitestReport.Test test = reported == null ? null : reported.get(key);
                if (failure != null) {
                    created.completeExceptionally(failure);
                } else if (test != null) {
                    created.complete(test);
                } else {
                    created.completeExceptionally(new IllegalStateException("Vitest ended the run without a result for the test"));
                }
            });
            return created;
        }

        // The run ended, with what it reports of each test by the id of the test
        void end(Map<String, VitestReport.Test> reported) {
            ended.complete(reported);
        }

        // The run failed, and so does every test of it that has not ended
        void fail(Throwable failure) {
            ended.completeExceptionally(failure);
        }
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

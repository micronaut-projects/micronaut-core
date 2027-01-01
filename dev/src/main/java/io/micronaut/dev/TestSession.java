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
package io.micronaut.dev;

import io.micronaut.context.reload.InPlaceResourceReloader;
import io.micronaut.context.reload.ResourceKind;
import io.micronaut.dev.change.ChangeSet;
import io.micronaut.dev.compile.ClassDependencyIndex;
import io.micronaut.dev.compile.OutputLock;
import io.micronaut.dev.compile.SiblingOutput;
import io.micronaut.dev.compile.SourceCompiler;
import io.micronaut.dev.compile.SourceKind;
import io.micronaut.dev.compile.SourceRoot;
import io.micronaut.dev.loader.GenerationClassLoader;
import io.micronaut.dev.manifest.DevManifest;
import io.micronaut.dev.manifest.TestSettings;
import io.micronaut.dev.test.Cancellation;
import io.micronaut.dev.test.JUnitXmlReportWriter;
import io.micronaut.dev.test.TestEventListener;
import io.micronaut.dev.test.TestEventListeners;
import io.micronaut.dev.test.TestFileNames;
import io.micronaut.dev.test.TestId;
import io.micronaut.dev.test.TestOutcome;
import io.micronaut.dev.test.TestProgressConsole;
import io.micronaut.dev.test.TestReportListener;
import io.micronaut.dev.test.TestRunRequest;
import io.micronaut.dev.test.TestRunStarted;
import io.micronaut.dev.test.TestRunSummary;
import io.micronaut.dev.test.TestRunner;
import io.micronaut.dev.test.TestSelection;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.concurrent.TimeoutException;

/**
 * Test mode: what a batch of changes does when the runtime runs the tests rather than the application.
 *
 * <p>The application's sources compile as in development mode, then the test sources, against the application's
 * output, with the classes the first compilation changed as the seed of the second: a test that references a
 * changed class compiles again. The tests to run are those whose classes reference a changed class, directly or
 * through other classes of either output, as the class files tell, together with the classes that failed last;
 * every test runs instead after a change of configuration or resources, when a changed class declares
 * compile-time constants, which javac inlines without a reference to follow, or when the settings ask for it. The
 * run happens on a new generation of the reloadable loader, so the tests and the classes under test are the
 * ones just compiled, and its events go to the JUnit XML reports and to the report listeners registered as
 * services.</p>
 *
 * <p>Except when the runner can patch the change in: a change of the class output that holds no class and only
 * changes resources the last run's generation holds, as a Python edit that changed only bodies, is offered to the
 * runner's {@link TestRunner#inPlaceReloader in-place reloader} for that generation. When it takes the change, the
 * generation's snapshot gets the new contents, the reloader applies them to what the runner keeps alive, and the
 * tests the change owes run on the same generation; so does a run that no change preceded, while the runner keeps state
 * built over the generation. Anything else, before the next run, gets a new generation.</p>
 *
 * @author graemerocher
 * @since 5.3.0
 */
final class TestSession {

    private static final Logger LOG = LoggerFactory.getLogger(TestSession.class);
    private static final String FAILED_LABEL = "failed";
    // where the build of the TypeScript sources keeps what it writes beside the classes of an output
    private static final String TYPESCRIPT_OUTPUT = "META-INF/micronaut/typescript/";

    private final DevRuntime runtime;
    private final DevManifest manifest;
    private final DevManifest tests;
    private final Map<SourceKind, SourceKind> testJoint;
    private final TestSettings settings;
    private final TestRunner runner;
    private final JUnitXmlReportWriter xml;
    private final List<TestReportListener> reports;
    private final TestProgressConsole console;
    // guarded by this
    private final Set<String> failedClasses = new LinkedHashSet<>();
    // what changed and no complete run has covered yet: a run cancelled, or not run while watching was off, leaves it owed
    private final Set<String> owedChanges = new LinkedHashSet<>();
    private boolean owedAll;
    private final Map<SourceKind, SourceChanges> retrySources = new LinkedHashMap<>();
    private final Map<SourceKind, SourceChanges> retryTestSources = new LinkedHashMap<>();
    // the class files as the last batch left them: the dependency indexes, the test classes, and the classes declaring constants
    private List<ClassDependencyIndex> indexes = List.of();
    private Set<String> knownTestClasses = Set.of();
    private Set<String> constantDeclarers = Set.of();
    private TestSelection lastSelection = TestSelection.all();
    private @Nullable TestRunSummary last;
    private int runs;
    private boolean compileFailed;
    private volatile boolean watching = true;
    private volatile @Nullable Cancellation current; // NOSONAR java:S3077 only the handle of the running tests is published; cancelling it is thread-safe
    // the state of each file reported, as the batch that named it last found it
    private final HandledFiles handledFiles = new HandledFiles();
    // on the reload thread: the loader of the last run, whether every change since it was made is in it, patched in,
    // and whether one was patched in, which makes the next run use it again
    private @Nullable ClassLoader runLoader;
    private boolean runLoaderCurrent;
    private boolean patchedSinceRun;

    TestSession(DevRuntime runtime, DevManifest manifest, Map<SourceKind, SourceCompiler> compilers) {
        this.runtime = runtime;
        this.manifest = manifest;
        this.tests = manifest.testView();
        this.testJoint = Compilations.jointOwners(tests, compilers);
        this.settings = manifest.testSettings();
        this.runner = runner(settings.runner());
        this.xml = new JUnitXmlReportWriter(settings.reports());
        this.reports = TestEventListeners.reportListeners(TestSession.class.getClassLoader());
        this.console = TestProgressConsole.create(() -> reportLocation(reports));
    }

    /**
     * @return The console the runs show on
     */
    TestProgressConsole console() {
        return console;
    }

    /**
     * @param reports The report listeners
     * @return Where the first report that has one opens, for the console to show
     */
    static @Nullable String reportLocation(List<TestReportListener> reports) {
        for (TestReportListener report : reports) {
            try {
                String location = report.location();
                if (location != null) {
                    return location;
                }
            } catch (RuntimeException e) {
                LOG.error("The test report {} failed: {}", report.getClass().getName(), e.getMessage(), e);
            }
        }
        return null;
    }

    /**
     * @return The tests seen as a manifest of their own
     */
    DevManifest tests() {
        return tests;
    }

    /**
     * @return The settings
     */
    TestSettings settings() {
        return settings;
    }

    private static TestRunner runner(String id) {
        List<String> available = new ArrayList<>();
        for (TestRunner candidate : ServiceLoader.load(TestRunner.class, TestRunner.class.getClassLoader())) {
            if (candidate.isAvailable()) {
                if (candidate.id().equals(id)) {
                    return candidate;
                }
                available.add(candidate.id());
            }
        }
        throw new IllegalStateException("No test runner " + id + " is available" + (available.isEmpty() ? ": put junit-platform-launcher on the launch classpath" : ", only " + available));
    }

    /**
     * Compiles a batch's changes and runs the tests they affect, or those asked for.
     */
    void handle(Map<SourceKind, SourceChanges> reportedSources, Map<SourceKind, SourceChanges> reportedTestSources,
                Map<ResourceKind, SourceChanges> reportedResources, boolean full, @Nullable TestRequest requested) {
        // the watcher's late report of a write a batch already handled, from a harness or an IDE, changes nothing
        Map<SourceKind, SourceChanges> sources = handledFiles.fresh(reportedSources);
        Map<SourceKind, SourceChanges> testSources = handledFiles.fresh(reportedTestSources);
        Map<ResourceKind, SourceChanges> resources = handledFiles.fresh(reportedResources);
        // the sources of a batch that did not compile are compiled again with the next one, a request included
        Map<SourceKind, SourceChanges> allSources;
        Map<SourceKind, SourceChanges> allTestSources;
        Set<String> previousConstants;
        synchronized (this) {
            allSources = merge(retrySources, sources);
            allTestSources = merge(retryTestSources, testSources);
            previousConstants = constantDeclarers;
        }
        // the application's outputs stay as compiled, by this process or another, until the tests compiled against them
        // and what changed was read
        OutputLock.Hold hold = runtime.outputLock().lock();
        try {
            CompileRound application = runtime.compileRound(manifest, runtime.jointOwners(), allSources, full, Set.of());
            if (application.failure() != null) {
                compilationFailed(application.failure(), allSources, allTestSources);
                return;
            }
            List<ClassDependencyIndex> applicationIndexes = scan(applicationOutputs());
            Set<String> applicationConstants = constantDeclarers(applicationIndexes);
            Set<String> seed = new LinkedHashSet<>(application.affectedClasses());
            // development mode of the project, compiling into the same output, may have compiled a change first, or
            // removed a deleted source's classes and their mapping: what the output holds since the last batch counts
            for (String className : runtime.peekOutputChanges().classNames()) {
                seed.add(ClassDependencyIndex.topLevelOf(className));
            }
            // javac inlined the constants of a changed class into the tests that read them, without a reference to follow,
            // whether the class declares them now or declared them before the change: every test compiles and runs again
            boolean constants = seed.stream().anyMatch(name -> previousConstants.contains(name) || applicationConstants.contains(name));
            CompileRound testRound = runtime.compileRound(tests, testJoint, allTestSources, full || constants, seed);
            if (testRound.failure() != null) {
                compilationFailed(testRound.failure(), allSources, allTestSources);
                return;
            }
            synchronized (this) {
                retrySources.clear();
                retryTestSources.clear();
            }
            compilationRecovered();
            List<ClassDependencyIndex> testIndexes = scan(outputs(tests, tests.sourceRoots()));
            List<ClassDependencyIndex> indexes = new ArrayList<>(applicationIndexes);
            indexes.addAll(testIndexes);
            Set<String> testClasses = new HashSet<>();
            for (ClassDependencyIndex index : testIndexes) {
                testClasses.addAll(index.classes());
            }
            Set<String> removedTests;
            Set<String> currentConstants = constantDeclarers(indexes);
            // a test helper's constants: its compiler recompiled the tests that inlined them, and they all run
            constants |= testRound.affectedClasses().stream().anyMatch(name -> previousConstants.contains(name) || currentConstants.contains(name));
            synchronized (this) {
                removedTests = new LinkedHashSet<>(knownTestClasses);
                removedTests.removeAll(testClasses);
                knownTestClasses = Set.copyOf(testClasses);
                constantDeclarers = currentConstants;
                this.indexes = List.copyOf(indexes);
            }
            if (!removedTests.isEmpty()) {
                testClassesRemoved(removedTests);
            }
            // a file of tests discovered from their files, deleted, or failed and deleted since: its results go, and its failure
            Set<String> goneFiles;
            synchronized (this) {
                goneFiles = goneTestFiles(tests.sourceRoots(), allTestSources, failedClasses);
            }
            if (!goneFiles.isEmpty()) {
                testClassesRemoved(goneFiles);
            }
            Set<String> resourcesBefore = runtime.outputResources();
            ChangeSet changes = runtime.takeOutputChanges();
            // the outputs are read: the tests run, or the next generation is made, without holding them
            hold.close();
            hold = () -> { };
            if (resources.values().stream().anyMatch(change -> !change.changed().isEmpty() || !change.deleted().isEmpty())) {
                // a configuration or other resource file read live changed: what the runner built from it is out of date,
                // and nothing is patched into it
                runLoaderCurrent = false;
            } else if (!changes.isEmpty()) {
                patchOrRetire(changes, resourcesBefore);
            }
            Set<String> changed = new LinkedHashSet<>(application.affectedClasses());
            changed.addAll(testRound.affectedClasses());
            for (String className : changes.classNames()) {
                changed.add(ClassDependencyIndex.topLevelOf(className));
            }
            changed.removeAll(removedTests);
            boolean fileTestsChanged = fileTestsChanged(tests.sourceRoots(), allSources, allTestSources, changed);
            // the tests written in TypeScript that the changed sources reach: their classes reach the application
            // through modules, which no class file names
            changed.addAll(typeScriptTests(allSources, allTestSources, changes));
            // what the build of the TypeScript sources writes beside the classes follows its sources, and is no resource
            boolean resourcesChanged = resources.values().stream().anyMatch(change -> !change.changed().isEmpty() || !change.deleted().isEmpty())
                || changes.changedResources().stream().anyMatch(name -> !name.startsWith(TYPESCRIPT_OUTPUT))
                || changes.removedResources().stream().anyMatch(name -> !name.startsWith(TYPESCRIPT_OUTPUT));
            synchronized (this) {
                owedChanges.addAll(changed);
                owedAll |= full || resourcesChanged || fileTestsChanged || constants || !settings.affectedOnly() && !changed.isEmpty();
            }
            if (requested != null) {
                run(requested(requested), requested != TestRequest.FAILED);
                return;
            }
            if (!watching) {
                console.note("Compiled; watching is off, so no test runs until one is asked for");
                return;
            }
            TestSelection selection = owed("affected");
            if (selection == null) {
                console.note("Nothing to test: no test depends on what changed");
                return;
            }
            run(selection, true);
        } finally {
            hold.close();
        }
    }

    private static Map<SourceKind, SourceChanges> merge(Map<SourceKind, SourceChanges> first, Map<SourceKind, SourceChanges> second) {
        Map<SourceKind, SourceChanges> merged = new LinkedHashMap<>();
        merged.putAll(first);
        second.forEach((kind, changes) -> merged.merge(kind, changes, SourceChanges::merge));
        return merged;
    }

    private List<ClassDependencyIndex> scan(List<Path> outputs) {
        List<ClassDependencyIndex> scanned = new ArrayList<>();
        // another process of the project, development mode, may be compiling into the application's outputs
        try (OutputLock.Hold hold = runtime.outputLock().lock()) {
            for (Path output : outputs) {
                scanned.add(ClassDependencyIndex.scan(output));
            }
        }
        return scanned;
    }

    private static Set<String> constantDeclarers(List<ClassDependencyIndex> indexes) {
        Set<String> declarers = new HashSet<>();
        for (ClassDependencyIndex index : indexes) {
            for (String className : index.classes()) {
                if (index.declaresConstants(className)) {
                    declarers.add(className);
                }
            }
        }
        return Set.copyOf(declarers);
    }

    /**
     * Test classes whose sources are gone: their results go, from the reports and from the failures.
     */
    private void testClassesRemoved(Set<String> classNames) {
        synchronized (this) {
            // the classes nested in a removed one went with it: their failures are recorded under their own names
            failedClasses.removeIf(name -> classNames.contains(name) || classNames.stream().anyMatch(removed -> name.startsWith(removed + "$")));
        }
        for (String className : classNames) {
            xml.remove(className);
        }
        for (TestReportListener report : reports) {
            try {
                report.testClassesRemoved(classNames);
            } catch (RuntimeException e) {
                LOG.error("The test report {} failed: {}", report.getClass().getName(), e.getMessage(), e);
            }
        }
    }

    /**
     * The tests that what is owed affects: every test when a full run is owed, else those the owed changes affect.
     *
     * @return The selection, null when nothing is owed, in which case nothing stays owed
     */
    private @Nullable TestSelection owed(String description) {
        Set<String> changed;
        synchronized (this) {
            if (owedAll) {
                return TestSelection.all();
            }
            changed = new LinkedHashSet<>(owedChanges);
        }
        TestSelection selection = changed.isEmpty() ? null : affected(changed, description);
        if (selection == null) {
            synchronized (this) {
                owedChanges.removeAll(changed);
            }
        }
        return selection;
    }

    /**
     * Reads the class files as they are when the runtime starts: the dependency indexes, the test classes and the
     * classes declaring constants, which the first change is compared with.
     */
    void prime() {
        List<ClassDependencyIndex> scanned = scan(applicationOutputs());
        List<ClassDependencyIndex> testIndexes = scan(outputs(tests, tests.sourceRoots()));
        scanned.addAll(testIndexes);
        Set<String> testClasses = new HashSet<>();
        for (ClassDependencyIndex index : testIndexes) {
            testClasses.addAll(index.classes());
        }
        synchronized (this) {
            indexes = List.copyOf(scanned);
            knownTestClasses = Set.copyOf(testClasses);
            constantDeclarers = constantDeclarers(scanned);
        }
    }

    private TestSelection requested(TestRequest requested) {
        TestSelection previous;
        Set<String> failed;
        synchronized (this) {
            previous = lastSelection;
            failed = new LinkedHashSet<>(failedClasses);
        }
        return switch (requested) {
            case ALL -> TestSelection.all();
            case FAILED -> failed.isEmpty() ? TestSelection.ofClasses(Set.of(), FAILED_LABEL) : TestSelection.ofClasses(failed, FAILED_LABEL);
            case RERUN -> {
                if (previous.everything()) {
                    yield TestSelection.all();
                }
                TestSelection affected = owed("rerun");
                if (affected != null && affected.everything()) {
                    yield affected;
                }
                Set<String> classes = new LinkedHashSet<>(previous.classes());
                classes.addAll(failed);
                if (affected != null) {
                    classes.addAll(affected.classes());
                }
                yield new TestSelection(false, classes, previous.methods(), previous.files(), List.of(), "rerun");
            }
        };
    }

    /**
     * The test classes the changed classes can affect, with the classes that failed last; every test when a changed
     * class declares compile-time constants.
     *
     * @return The selection, null when no test depends on the change
     */
    private @Nullable TestSelection affected(Set<String> changed, String description) {
        List<ClassDependencyIndex> scanned;
        Set<String> testClasses;
        synchronized (this) {
            scanned = indexes;
            testClasses = knownTestClasses;
        }
        Set<String> reached = new LinkedHashSet<>(changed);
        Deque<String> queue = new ArrayDeque<>(changed);
        while (!queue.isEmpty()) {
            String next = queue.poll();
            for (ClassDependencyIndex index : scanned) {
                for (String dependent : index.dependentsOf(next)) {
                    if (reached.add(dependent)) {
                        queue.add(dependent);
                    }
                }
            }
        }
        Set<String> selected = new LinkedHashSet<>();
        for (String className : reached) {
            if (testClasses.contains(className)) {
                selected.add(className);
            }
        }
        synchronized (this) {
            for (String failed : failedClasses) {
                // a class of the outputs, or a file of tests an engine discovers from their source files, as pytest's
                if (testClasses.contains(failed) || isTestFile(tests.sourceRoots(), failed)) {
                    selected.add(failed);
                }
            }
        }
        return selected.isEmpty() ? null : TestSelection.ofClasses(selected, description);
    }

    /**
     * The names of results of files of tests discovered from their files, as pytest's, that are gone: those of the
     * files a batch deleted, and the failed ones whose files are no longer there.
     *
     * @param roots The test source roots
     * @param testSources The batch's changes of the test sources
     * @param failed The names of the failed results
     * @return The names whose results go
     */
    static Set<String> goneTestFiles(List<SourceRoot> roots, Map<SourceKind, SourceChanges> testSources, Collection<String> failed) {
        Set<String> gone = new LinkedHashSet<>();
        testSources.forEach((kind, change) -> {
            if (!isJvmKind(kind)) {
                for (Path deleted : change.deleted()) {
                    gone.addAll(resultNamesOf(roots, deleted));
                }
            }
        });
        for (String name : failed) {
            if (isTestFileName(roots, name) && !isTestFile(roots, name)) {
                gone.add(name);
            }
        }
        return gone;
    }

    /**
     * Whether a batch runs every test for tests discovered from their files, as pytest's: such a test has no class
     * whose change can be followed, nor can a change of the application be followed to it, so a change of one of
     * them, or with any of them, of the application, runs every test.
     *
     * @param roots The test source roots
     * @param sources The batch's changes of the application's sources
     * @param testSources The batch's changes of the test sources
     * @param changed The classes the batch changed
     * @return Whether every test runs
     */
    static boolean fileTestsChanged(List<SourceRoot> roots, Map<SourceKind, SourceChanges> sources,
                                    Map<SourceKind, SourceChanges> testSources, Set<String> changed) {
        boolean testFileChanged = testSources.entrySet().stream()
            .anyMatch(entry -> !isJvmKind(entry.getKey()) && (!entry.getValue().changed().isEmpty() || !entry.getValue().deleted().isEmpty()));
        if (testFileChanged) {
            return true;
        }
        boolean fileTests = roots.stream().anyMatch(root -> !isJvmKind(root.kind()));
        return fileTests && (!changed.isEmpty() || sources.values().stream().anyMatch(change -> !change.changed().isEmpty() || !change.deleted().isEmpty()));
    }

    /**
     * Whether results are grouped under a file of a test source root whose tests are discovered from their files, as
     * pytest's, rather than under a class: the file is selected again by that name.
     */
    static boolean isTestFile(List<SourceRoot> roots, String name) {
        for (SourceRoot root : roots) {
            SourceKind kind = root.kind();
            if (isJvmKind(kind)) {
                continue;
            }
            Path rootPath = root.path().toAbsolutePath().normalize();
            // a file another root holds at the same relative path is named relative to the directory the roots share
            Path shared = TestFileNames.base(roots, rootPath, false);
            for (String extension : kind.extensions()) {
                if (name.endsWith("." + extension) && isFileOfRoot(root, rootPath, shared, name)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Whether a name of results names a file of a test source root: relative to the root, to its parent, or to the
     * directory the roots share, when the file it names there is within the root.
     *
     * @param root     The test source root
     * @param rootPath Its absolute, normalized path
     * @param shared   The directory the roots share, or null
     * @param name     The name
     * @return Whether the file is there
     */
    private static boolean isFileOfRoot(SourceRoot root, Path rootPath, @Nullable Path shared, String name) {
        if (Files.isRegularFile(root.path().resolve(name).normalize()) || Files.isRegularFile(root.path().resolveSibling(name).normalize())) {
            return true;
        }
        if (shared == null) {
            return false;
        }
        Path inShared = shared.resolve(name).normalize();
        return inShared.startsWith(rootPath) && Files.isRegularFile(inShared);
    }

    /**
     * Whether a name of results names a file of tests discovered from their files, whether or not it is there.
     */
    static boolean isTestFileName(List<SourceRoot> roots, String name) {
        for (SourceRoot root : roots) {
            if (!isJvmKind(root.kind())) {
                for (String extension : root.kind().extensions()) {
                    if (name.endsWith("." + extension)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /**
     * The names the results of a file of tests discovered from their files may be grouped under: its path relative to
     * its test source root, or to the directory holding the root.
     */
    static Set<String> resultNamesOf(List<SourceRoot> roots, Path file) {
        Set<String> names = new LinkedHashSet<>();
        Path absolute = file.toAbsolutePath().normalize();
        for (SourceRoot root : roots) {
            Path base = root.path().toAbsolutePath().normalize();
            if (!isJvmKind(root.kind()) && absolute.startsWith(base)) {
                names.add(base.relativize(absolute).toString().replace('\\', '/'));
                if (base.getParent() != null) {
                    names.add(base.getParent().relativize(absolute).toString().replace('\\', '/'));
                }
                Path shared = TestFileNames.base(roots, base, false);
                if (shared != null) {
                    // the name of a file another root holds at the same relative path
                    names.add(TestFileNames.slashed(shared.relativize(absolute)));
                }
                names.add(TestFileNames.slashed(base) + "/" + TestFileNames.slashed(base.relativize(absolute)));
            }
        }
        return names;
    }

    // Whether the tests of a language are classes of the outputs. Those written in TypeScript are: the build writes
    // one for each test file, and what a change of them or of the application affects is read from their sources
    private static boolean isJvmKind(SourceKind kind) {
        return kind == SourceKind.JAVA || kind == SourceKind.KOTLIN || kind == SourceKind.GROOVY || kind == SourceKind.TYPESCRIPT;
    }

    private Set<String> typeScriptTests(Map<SourceKind, SourceChanges> sources, Map<SourceKind, SourceChanges> testSources, ChangeSet changes) {
        List<Path> testRoots = roots(tests.sourceRoots());
        if (testRoots.isEmpty()) {
            return Set.of();
        }
        Set<String> outputs = new LinkedHashSet<>(changes.changedResources());
        outputs.addAll(changes.removedResources());
        boolean other = sources.entrySet().stream()
            .anyMatch(entry -> entry.getKey() != SourceKind.TYPESCRIPT && (!entry.getValue().changed().isEmpty() || !entry.getValue().deleted().isEmpty()));
        return TypeScriptAffectedTests.of(roots(manifest.sourceRoots()), testRoots, files(sources), files(testSources), outputs, other);
    }

    private static List<Path> roots(List<SourceRoot> roots) {
        return roots.stream().filter(root -> root.kind() == SourceKind.TYPESCRIPT).map(SourceRoot::path).toList();
    }

    private static Set<Path> files(Map<SourceKind, SourceChanges> sources) {
        SourceChanges changes = sources.get(SourceKind.TYPESCRIPT);
        if (changes == null) {
            return Set.of();
        }
        Set<Path> files = new LinkedHashSet<>(changes.changed());
        files.addAll(changes.deleted());
        return files;
    }

    private List<Path> applicationOutputs() {
        List<Path> outputs = new ArrayList<>(outputs(manifest, manifest.sourceRoots()));
        SiblingOutput siblings = manifest.siblingOutput();
        if (siblings != null) {
            outputs.add(siblings.classes());
        }
        return outputs;
    }

    private static List<Path> outputs(DevManifest target, List<SourceRoot> roots) {
        Set<Path> outputs = new LinkedHashSet<>();
        for (SourceRoot root : roots) {
            outputs.add(target.classOutput(root.kind()));
        }
        return List.copyOf(outputs);
    }

    /**
     * Runs tests on a new generation.
     *
     * @param requested Which tests
     * @param coversOwed Whether the run covers what is owed, so that it is no longer owed once the run completes
     */
    private void run(TestSelection requested, boolean coversOwed) {
        TestSelection selection = requested.withPatterns(settings.patterns());
        if (selection.isEmpty()) {
            console.note("No test to run for " + selection.description());
            return;
        }
        String runId;
        synchronized (this) {
            runId = "run-" + (runs + 1);
        }
        ClassLoader generation;
        ClassLoader lastLoader = runLoader;
        if (runLoaderCurrent && lastLoader != null && lastLoader == runtime.currentGeneration() && (patchedSinceRun || keepsState(lastLoader))) {
            // every change since the last run was patched into its generation, or nothing changed and the runner keeps
            // state built over it: that state lives on
            generation = lastLoader;
        } else {
            generation = runtime.newGeneration();
        }
        runLoader = generation;
        runLoaderCurrent = true;
        patchedSinceRun = false;
        Cancellation cancellation = new Cancellation();
        current = cancellation;
        List<TestEventListener> listeners = new ArrayList<>();
        listeners.add(xml);
        listeners.addAll(reports);
        listeners.add(new FailureTracker());
        // last: the summary it prints follows the reports' files
        listeners.add(console);
        TestRunRequest request = new TestRunRequest(runId, generation, outputs(tests, tests.sourceRoots()), tests.sourceRoots(), selection, settings.parameters());
        TestRunSummary summary;
        try {
            summary = runner.run(request, TestEventListeners.composite(listeners), cancellation);
        } finally {
            current = null;
        }
        synchronized (this) {
            last = summary;
            lastSelection = requested;
            runs++;
            if (summary.complete() && (coversOwed || selection.everything() && selection.patterns().isEmpty())) {
                // the batches that arrive during a run are handled after it: what is owed now is what this run covered
                owedChanges.clear();
                owedAll = false;
            }
            notifyAll();
        }
        // the console showed the run
        LOG.debug("{} {}: {} passed, {} failed, {} errored, {} skipped in {} ms on generation {}{}", selection.everything() ? "All tests" : "Tests " + selection.description(),
            summary.isSuccess() ? "passed" : FAILED_LABEL, summary.passed(), summary.failed(), summary.errored(), summary.skipped(), summary.duration().toMillis(),
            generation instanceof GenerationClassLoader g ? g.generation() : runtime.generation(), summary.cancelled() ? " (cancelled)" : "");
        if (!settings.once() && runtime.isGenerationBudgetSpent()) {
            // the run that spent the budget completed: the next one is the relaunched process's. Checked after a run,
            // not before, so that what a change owes is tested before the process goes
            runtime.requestRelaunch();
            return;
        }
        runtime.detectLeaks();
    }

    /**
     * Whether the runner keeps state built over a loader, which it would patch a change into.
     */
    private boolean keepsState(ClassLoader loader) {
        try {
            return runner.inPlaceReloader(loader).isPresent();
        } catch (RuntimeException | LinkageError e) {
            LOG.debug("The test runner {} failed to offer an in-place reloader", runner.id(), e);
            return false;
        }
    }

    /**
     * Patches a change of the class output into the last run's generation, when the runner keeps state built over it
     * that can take the change, so that the next run uses that generation again; otherwise the next run gets a new one.
     *
     * @param changes The change
     * @param before The resources the output held before it
     */
    private void patchOrRetire(ChangeSet changes, Set<String> before) {
        ClassLoader lastLoader = runLoader;
        InPlaceResourceReloader.Result result = null;
        if (runLoaderCurrent && lastLoader != null && lastLoader == runtime.currentGeneration() && runtime.inPlaceUpdates().isPatchable(changes, before)) {
            long start = System.nanoTime();
            Optional<InPlaceResourceReloader> reloader;
            try {
                reloader = runner.inPlaceReloader(lastLoader);
            } catch (RuntimeException | LinkageError e) {
                LOG.debug("The test runner {} failed to offer an in-place reloader", runner.id(), e);
                reloader = Optional.empty();
            }
            if (reloader.isPresent()) {
                result = runtime.inPlaceUpdates().patchGeneration(changes, List.of(reloader.get()), "the tests run on a new generation");
            }
            if (result != null) {
                LOG.info("Patched {} {} in place in {} ms: the tests run on generation {} again", result.count(), result.unit(),
                    Duration.ofNanos(System.nanoTime() - start).toMillis(), runtime.generation());
            }
        }
        if (result == null) {
            runLoaderCurrent = false;
        } else {
            patchedSinceRun = true;
        }
    }

    private void compilationFailed(CompileFailure failure, Map<SourceKind, SourceChanges> sources, Map<SourceKind, SourceChanges> testSources) {
        // the console shows the errors
        runtime.compilationFailed(failure);
        console.compilationFailed(failure);
        synchronized (this) {
            compileFailed = true;
            retrySources.clear();
            retrySources.putAll(sources);
            retryTestSources.clear();
            retryTestSources.putAll(testSources);
        }
        for (TestReportListener report : reports) {
            try {
                report.compilationFailed(failure);
            } catch (RuntimeException e) {
                LOG.error("The test report {} failed: {}", report.getClass().getName(), e.getMessage(), e);
            }
        }
    }

    private void compilationRecovered() {
        runtime.compilationRecovered();
        boolean recovered;
        synchronized (this) {
            recovered = compileFailed;
            compileFailed = false;
        }
        if (recovered) {
            for (TestReportListener report : reports) {
                try {
                    report.compilationRecovered();
                } catch (RuntimeException e) {
                    LOG.error("The test report {} failed: {}", report.getClass().getName(), e.getMessage(), e);
                }
            }
        }
    }

    /**
     * Asks the run under way, if any, to stop for a batch that arrived, unless the batch only reports again files in
     * the state a batch already handled found them: the watcher's late report of a write the run covers.
     *
     * @param batch The batch
     */
    void cancelRun(Pending batch) {
        if (current != null && !handledFiles.isHandled(batch)) {
            cancelRun();
        }
    }

    /**
     * Asks the run under way, if any, to stop: a change arrived that the next run covers.
     */
    void cancelRun() {
        Cancellation cancellation = current;
        if (cancellation != null) {
            cancellation.cancel();
        }
    }

    void watching(boolean watching) {
        this.watching = watching;
    }

    boolean isWatching() {
        return watching;
    }

    synchronized @Nullable TestRunSummary lastRun() {
        return last;
    }

    synchronized int runs() {
        return runs;
    }

    synchronized Set<String> failedClasses() {
        return Set.copyOf(failedClasses);
    }

    /**
     * Waits for a run to finish.
     *
     * @param run The run, counted from one
     * @param timeout How long to wait
     * @return Its summary
     * @throws TimeoutException if it did not finish in time
     */
    synchronized TestRunSummary awaitRun(int run, Duration timeout) throws TimeoutException {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (runs < run) {
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) {
                throw new TimeoutException("Test run " + run + " did not finish within " + timeout);
            }
            try {
                wait(Math.max(1, remaining / 1_000_000));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new TimeoutException("Interrupted while waiting for test run " + run);
            }
        }
        TestRunSummary summary = last;
        if (summary == null) {
            throw new IllegalStateException("No test run finished");
        }
        return summary;
    }

    /**
     * Keeps the classes with failures: a complete run replaces what it knows of the classes it ran and of those it
     * selected by name, which may no longer hold a test, and a complete run of every test with no pattern replaces it
     * all; one cut short only adds to it.
     */
    private final class FailureTracker implements TestEventListener {
        private final Set<String> ran = new HashSet<>();
        private final Set<String> failed = new LinkedHashSet<>();
        private TestSelection selection = TestSelection.all();

        @Override
        public void runStarted(TestRunStarted event) {
            ran.clear();
            failed.clear();
            selection = event.selection();
        }

        @Override
        public void testFinished(TestId test, TestOutcome outcome) {
            ran.add(test.className());
            if (outcome.status().isFailure()) {
                failed.add(test.className());
            }
        }

        @Override
        public void runFinished(TestRunSummary summary) {
            synchronized (TestSession.this) {
                if (summary.complete()) {
                    failedClasses.removeAll(ran);
                    if (selection.patterns().isEmpty()) {
                        if (selection.everything()) {
                            // every test there is ran: a class that reported nothing has no test left
                            failedClasses.clear();
                        } else {
                            // a class selected by name ran in full, with the classes nested in it, whether or not it reported
                            for (String className : selection.classes()) {
                                failedClasses.removeIf(name -> name.equals(className) || name.startsWith(className + "$"));
                            }
                        }
                    }
                }
                failedClasses.addAll(failed);
            }
        }
    }
}

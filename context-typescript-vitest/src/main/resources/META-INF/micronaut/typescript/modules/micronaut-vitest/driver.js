// Runs test files with the vitest package of version 5: its runner, reached by the entry Vitest's own browser mode
// uses, and its TestRunner, the class that ties the runner to `expect`, to snapshots and to the state of a worker.
// The test files import the real `vitest` module. Java starts the run on an event loop and reads the report when
// the promise settles.
import "./process.js";
import { processError, startTests } from "vitest/internal/browser";
import { TestRunner } from "vitest";
import { clearJavaThrown, collectedOf, configuration, javaThrown, reportOf, suitesOf, testReport, unhandledReport } from "./report.js";
import { installMocker } from "./mocker.js";

// A Java exception thrown in a test is an Error to JavaScript. Vitest writes the error of a failed test by walking it
// with a WeakMap, which takes no Java object, unless the error gives what is to be written with toJSON: a Java
// exception does, its name, message and stack, and the number Java finds the exception itself by, with its frames
// and its causes. Any other error has no toJSON, as before.
if (!Object.hasOwn(Error.prototype, "toJSON")) {
    Object.defineProperty(Error.prototype, "toJSON", {
        configurable: true,
        get() {
            return typeof this.getMessage === "function" && typeof this.printStackTrace === "function"
                ? () => ({
                    name: String(this.name),
                    message: String(this.message),
                    stack: this.stack === undefined ? undefined : String(this.stack),
                    javaThrown: javaThrown(this)
                })
                : undefined;
        }
    });
}

// The snapshot files the run wrote, by their path, where Java can read them. Vitest reads and writes them through an
// environment. A file is named after the TypeScript source of the test file, as Vitest names it on Node, in a
// directory __snapshots__ beside it. Where Java gives the run a store, a file is read from it and written to it too:
// the directory of the test sources, where the files are kept with them.
const snapshotFiles = new Map();
// The snapshots each test file keeps that no test checked, by the TypeScript source of the file, where Vitest keeps them
const obsoleteSnapshots = new Map();
let snapshotStore = null;
const snapshotEnvironment = {
    getVersion: () => "1",
    getHeader: () => "// Vitest Snapshot v1, https://vitest.dev/guide/snapshot.html",
    resolvePath: async (filepath) => filepath.replace(/\.js$/, ".ts").replace(/([^/]+)$/, "__snapshots__/$1.snap"),
    resolveRawPath: async (testPath, rawPath) => rawPath,
    saveSnapshotFile: async (filepath, snapshot) => {
        snapshotFiles.set(filepath, snapshot);
        if (snapshotStore?.write) {
            snapshotStore.write(filepath, snapshot);
        }
    },
    readSnapshotFile: async (filepath) => {
        if (snapshotFiles.has(filepath)) {
            return snapshotFiles.get(filepath);
        }
        return snapshotStore?.read ? (snapshotStore.read(filepath) ?? null) : null;
    },
    removeSnapshotFile: async (filepath) => {
        snapshotFiles.delete(filepath);
        if (snapshotStore?.remove) {
            snapshotStore.remove(filepath);
        }
    }
};

// Lets the event loop turn, also where a test has put timers of its own in the place of those of the loop
const { setImmediate } = globalThis;
const turn = () => new Promise((resolve) => setImmediate(resolve));

// The run of the loop that the next one waits for: the runs of a loop share its globals, as the worker of Vitest and
// its mocker, so one runs after the other, whether the one before passed or failed
let running = Promise.resolve();

export class Driver {
    // events, where Java gives them, is told of the tests of the files once they are collected, and of each test as it
    // ends, so that JUnit ends a test when Vitest does. name selects tests, as -t does on the command line of Vitest.
    // modules, where Java gives it, is what a module is put in the place of another through, for vi.mock. uncaught
    // gives the errors that nothing has caught on the event loop so far, and forgets them. intercept, where Java gives
    // it, runs a test through the interceptors of Micronaut Test, such as the transactions of Micronaut Data.
    static run(files, beans, snapshots, events, name, modules, uncaught, intercept) {
        const run = running.then(() => runFiles(files, beans, snapshots, events, name, modules, uncaught, intercept));
        running = run.then(() => undefined, () => undefined);
        return run;
    }
}

async function runFiles(files, beans, snapshots, events, name, modules, uncaught, intercept) {
    clearJavaThrown();
    const mocker = modules ? installMocker(modules) : null;
    try {
        return await runTests(files, beans, snapshots, events, name, uncaught, intercept);
    } finally {
        // what the tests put in the place of modules is taken away, whether they passed or failed, so that the
        // files that run next on the loop, and its beans, are given the modules themselves
        await mocker?.restore();
    }
}

// Runs each test of the files through the interceptors of Micronaut Test, with its hooks and with those of aroundEach
// inside: a transaction they begin is the one its beforeEach, its body and its afterEach see, and each attempt of a test
// that is tried again has its own.
function interceptTests(runner, files, intercept) {
    // what calls a function with the propagated context of a test that runs, by the test
    const contexts = new WeakMap();
    // the tests with a hook of aroundEach that failed: Vitest fails the test for it once every such hook has returned,
    // which is after the interceptors have
    const failedAround = new WeakSet();
    // The propagated context follows the tasks of the event loop, and Vitest is not compiled to keep it as a file of the
    // application is. A hook or a test that waited for a promise which another test settled, as tests that run at once
    // may, ends in a task of the other: Vitest goes on from a task of the test itself.
    const kept = async (test, body) => {
        try {
            return await body();
        } finally {
            await contexts.get(test)?.(turn);
        }
    };
    const keep = (hooks, testOf) => {
        // with the timeouts Vitest keeps on a hook
        hooks.forEach((hook, index) => {
            hooks[index] = Object.assign((...args) => kept(testOf(args), () => hook(...args)), hook);
        });
    };
    const visit = (suite) => {
        const hooks = TestRunner.getSuiteHooks(suite);
        keep(hooks.beforeEach, ([context]) => context.task);
        keep(hooks.afterEach, ([context]) => context.task);
        keep(hooks.aroundEach, ([, context]) => context.task);
        hooks.aroundEach.forEach((hook, index) => {
            hooks.aroundEach[index] = Object.assign(async (...args) => {
                try {
                    await hook(...args);
                } catch (error) {
                    failedAround.add(args[1].task);
                    throw error;
                }
            }, hook);
        });
        suite.tasks.filter((task) => task.type === "suite").forEach(visit);
    };
    for (const file of files) {
        if (!TestRunner.getSuiteHooks(file)) {
            // it could not be imported, which Vitest reports: it has no hooks and no tests
            continue;
        }
        visit(file);
        TestRunner.getSuiteHooks(file).aroundEach.unshift((runTest, { task }) => intercept(task.name, async (within) => {
            contexts.set(task, within);
            failedAround.delete(task);
            await runTest();
            // told to the interceptors, which do not commit what a test did that failed. One that is to fail, as with
            // it.fails, either has or is reported for having passed
            return task.result.state === "fail" || failedAround.has(task) || task.fails === true;
        }));
    }
    runner.runTask = (test) => kept(test, () => TestRunner.getTestFn(test)());
}

async function runTests(files, beans, snapshots, events, name, uncaught, intercept) {
    // what `inject` of micronaut/test asks, a module the test files import
    globalThis.__micronautTestBeans = beans;
    snapshotFiles.clear();
    obsoleteSnapshots.clear();
    snapshotStore = snapshots ?? null;
    const config = {
        ...configuration(),
        testNamePattern: name ? new RegExp(name) : undefined,
        snapshotOptions: { updateSnapshot: snapshotStore?.update ?? "new", expand: false, snapshotEnvironment },
        expect: {},
        fakeTimers: {},
        experimental: { viteModuleRunner: true, traceTimeline: false, importDurations: { limit: 0 } }
    };
    // The state Vitest keeps for a worker. A pool of Vitest fills it in; here it holds what the run has.
    globalThis.__vitest_worker__ = {
        config,
        ctx: { pool: "micronaut", config },
        environment: { name: "micronaut" },
        providedContext: {},
        resolvingModules: new Set(),
        evaluatedModules: { idToModuleMap: new Map() },
        durations: { environment: 0, prepare: 0 },
        onCleanup() {
        },
        rpc: {
            // what Vitest says of the snapshots of a file as it finishes it. Where every snapshot is written again the
            // obsolete ones were removed, and where none is the file failed; otherwise they are kept, as on Node
            snapshotSaved: async (result) => {
                if (result.unchecked > 0 && config.snapshotOptions.updateSnapshot === "new") {
                    obsoleteSnapshots.set(result.filepath.replace(/\.js$/, ".ts"), result.uncheckedKeys);
                }
            }
        }
    };
    const runner = new TestRunner(config);
    runner.moduleRunner = { import: (filepath) => import(filepath) };
    runner.__setTraces({ $: (name, options, body) => (body || options)() });
    const collectStart = runner.onCollectStart.bind(runner);
    runner.onCollectStart = (file) => {
        globalThis.__vitest_worker__.filepath = file.filepath;
        return collectStart(file);
    };
    const onCollected = runner.onCollected?.bind(runner);
    runner.onCollected = async (collectedFiles) => {
        await onCollected?.(collectedFiles);
        if (intercept) {
            interceptTests(runner, collectedFiles, intercept);
        }
        events?.collected(collectedOf(collectedFiles));
    };
    if (events) {
        // after the runner of Vitest, which checks the snapshots and assertions of the test as it ends it. A test
        // that does not run, as one that is skipped, is not ended here, and Java ends it by the report of the run
        const onAfterRunTask = runner.onAfterRunTask?.bind(runner);
        runner.onAfterRunTask = async (test) => {
            await onAfterRunTask?.(test);
            events.finished(testReport(test, suitesOf(test)));
        };
    }
    const collected = await startTests(Array.from(files), runner);
    // As Vitest does, what nothing caught as the files ran, a promise that was rejected or what a timer threw, fails
    // them, though their tests passed. The event loop says that nothing handles a promise once the task that rejected
    // it has ended, in a task behind it, which is the first turn or the second.
    await turn();
    await turn();
    const tests = [...reportOf(collected), ...unhandledReport(collected, Array.from(uncaught(), (error) => processError(error)))];
    return { tests, snapshots: Object.fromEntries(snapshotFiles), obsolete: Object.fromEntries(obsoleteSnapshots) };
}

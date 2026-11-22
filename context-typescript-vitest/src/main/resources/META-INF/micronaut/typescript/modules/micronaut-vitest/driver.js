// Runs test files with the vitest package of version 5: its runner, reached by the entry Vitest's own browser mode
// uses, and its TestRunner, the class that ties the runner to `expect`, to snapshots and to the state of a worker.
// The test files import the real `vitest` module. Java starts the run on an event loop and reads the report when
// the promise settles.
import "./process.js";
import { startTests } from "vitest/internal/browser";
import { TestRunner } from "vitest";
import { configuration, reportOf } from "./report.js";

// A Java exception thrown in a test is an Error to JavaScript. Vitest writes the error of a failed test by walking it
// with a WeakMap, which takes no Java object, unless the error gives what is to be written with toJSON: a Java
// exception does, its name, message and stack. Any other error has no toJSON, as before.
if (!Object.hasOwn(Error.prototype, "toJSON")) {
    Object.defineProperty(Error.prototype, "toJSON", {
        configurable: true,
        get() {
            return typeof this.getMessage === "function" && typeof this.printStackTrace === "function"
                ? () => ({ name: String(this.name), message: String(this.message), stack: this.stack === undefined ? undefined : String(this.stack) })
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

export class Driver {
    static async run(files, beans, snapshots) {
        // what `inject` of micronaut/test asks, a module the test files import
        globalThis.__micronautTestBeans = beans;
        snapshotFiles.clear();
        obsoleteSnapshots.clear();
        snapshotStore = snapshots ?? null;
        const config = {
            ...configuration(),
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
        const collected = await startTests(Array.from(files), runner);
        return { tests: reportOf(collected), snapshots: Object.fromEntries(snapshotFiles), obsolete: Object.fromEntries(obsoleteSnapshots) };
    }
}

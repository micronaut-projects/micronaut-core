// Runs test files with the vitest package of version 5: its runner, reached by the entry Vitest's own browser mode
// uses, and its TestRunner, the class that ties the runner to `expect`, to snapshots and to the state of a worker.
// The test files import the real `vitest` module. Java starts the run on an event loop and reads the report when
// the promise settles.
import "./platform.js";
import "./process.js";
import { startTests } from "vitest/internal/browser";
import { TestRunner } from "vitest";
import { configuration, reportOf } from "./report.js";

// The snapshot files of the run, by their path. Vitest reads and writes them through an environment; this one keeps
// them in memory, where Java can read what was written.
const snapshotFiles = new Map();
const snapshotEnvironment = {
    getVersion: () => "1",
    getHeader: () => "// Vitest Snapshot v1, https://vitest.dev/guide/snapshot.html",
    resolvePath: async (filepath) => filepath.replace(/([^/]+)$/, "__snapshots__/$1.snap"),
    resolveRawPath: async (testPath, rawPath) => rawPath,
    saveSnapshotFile: async (filepath, snapshot) => {
        snapshotFiles.set(filepath, snapshot);
    },
    readSnapshotFile: async (filepath) => (snapshotFiles.has(filepath) ? snapshotFiles.get(filepath) : null),
    removeSnapshotFile: async (filepath) => {
        snapshotFiles.delete(filepath);
    }
};

export class Driver {
    static async run(files, beans) {
        // what `inject` of micronaut/test asks, a module the test files import
        globalThis.__micronautTestBeans = beans;
        const config = {
            ...configuration(),
            snapshotOptions: { updateSnapshot: "new", expand: false, snapshotEnvironment },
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
                snapshotSaved: async () => undefined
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
        return reportOf(await startTests(JSON.parse(files), runner));
    }

    static snapshots() {
        return JSON.stringify(Object.fromEntries(snapshotFiles));
    }
}

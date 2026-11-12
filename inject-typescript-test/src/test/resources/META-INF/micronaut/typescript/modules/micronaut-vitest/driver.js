// Runs test files with Vitest's runner and reports every test as data: Java starts it on an event loop and reads
// the report when the promise settles.
import "./platform.js";
import { startTests } from "@vitest/runner";

function report(task, path, tests) {
    if (task.type === "test") {
        const result = task.result || {};
        tests.push({
            name: task.name,
            suites: path,
            state: result.state || task.mode,
            duration: result.duration,
            errors: (result.errors || []).map((error) => ({
                name: error.name,
                message: error.message,
                stack: error.stack,
                diff: error.diff,
                expected: error.expected,
                actual: error.actual
            }))
        });
        return;
    }
    for (const child of task.tasks || []) {
        report(child, [...path, task.name], tests);
    }
}

export class Driver {
    static async run(files, beans) {
        // what `inject` of micronaut/test asks, a module the test files import
        globalThis.__micronautTestBeans = beans;
        const runner = {
            config: {
                root: "/",
                name: undefined,
                setupFiles: [],
                passWithNoTests: true,
                testNamePattern: undefined,
                allowOnly: true,
                sequence: { shuffle: false, concurrent: false, seed: 0, hooks: "stack", setupFiles: "list" },
                chaiConfig: undefined,
                maxConcurrency: 5,
                testTimeout: 5000,
                hookTimeout: 10000,
                retry: 0,
                includeTaskLocation: false,
                tags: [],
                tagsFilter: undefined,
                strictTags: false
            },
            importFile(filepath) {
                return import(filepath);
            }
        };
        const tests = [];
        for (const file of await startTests(JSON.parse(files), runner)) {
            // a file that cannot be imported has no tests and an error of its own
            if (file.result && file.result.errors && file.result.errors.length > 0 && file.tasks.length === 0) {
                tests.push({ name: file.filepath, suites: [], state: "fail", errors: file.result.errors.map((error) => ({ name: error.name, message: error.message, stack: error.stack })) });
            }
            for (const task of file.tasks) {
                report(task, [], tests);
            }
        }
        return JSON.stringify(tests);
    }
}

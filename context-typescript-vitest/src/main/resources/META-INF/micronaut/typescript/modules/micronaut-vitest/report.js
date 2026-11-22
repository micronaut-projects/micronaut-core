// What Java is told of a run: every test of the files Vitest's runner collected and ran, as objects Java reads.
// The id names a test in the events of the run, which tell Java of each test as Vitest collects and ends it.
export function testReport(task, path) {
    const result = task.result || {};
    return {
        id: task.id,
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
    };
}

function report(task, path, tests) {
    if (task.type === "test") {
        tests.push(testReport(task, path));
        return;
    }
    for (const child of task.tasks || []) {
        report(child, [...path, task.name], tests);
    }
}

// The names of the suites a test is in, from the outermost, without its file
export function suitesOf(task) {
    const suites = [];
    for (let suite = task.suite; suite && suite !== task.file && suite.filepath === undefined; suite = suite.suite) {
        suites.unshift(suite.name);
    }
    return suites;
}

// The tests of files as Vitest collected them, before they run: their id, name and suites
export function collectedOf(files) {
    return reportOf(files).filter((test) => test.id !== undefined).map((test) => ({ id: test.id, name: test.name, suites: test.suites }));
}

export function reportOf(files) {
    const tests = [];
    for (const file of files) {
        for (const task of file.tasks) {
            report(task, [], tests);
        }
        // a file that cannot be imported has no tests and an error of its own, and a file that has tests may fail as
        // a whole after them, as with snapshots that no test checked where none may be written
        if (file.result && file.result.errors && file.result.errors.length > 0) {
            tests.push({ id: undefined, name: file.filepath, suites: [], state: "fail", errors: file.result.errors.map((error) => ({ name: error.name, message: error.message, stack: error.stack })) });
        }
    }
    return tests;
}

// What the runner is configured with. Vitest's own configuration has many more settings; these are the ones its
// runner reads.
export function configuration() {
    return {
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
    };
}

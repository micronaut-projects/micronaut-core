// A library bundled into the vitest package reads process.env.NODE_ENV as it loads. The run time has a process with
// the environment of the JVM; where that sets no NODE_ENV, a run of tests has "test", as Vitest sets it on Node.
if (typeof globalThis.process === "undefined") {
    globalThis.process = { env: {} };
}
globalThis.process.env.NODE_ENV ??= "test";

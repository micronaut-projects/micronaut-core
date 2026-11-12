// A library bundled into the vitest package reads process.env.NODE_ENV as it loads. A bundler replaces the
// expression for a browser; here an object answers it, with nothing else of Node's process on it.
if (typeof globalThis.process === "undefined") {
    globalThis.process = { env: { NODE_ENV: "test" } };
}

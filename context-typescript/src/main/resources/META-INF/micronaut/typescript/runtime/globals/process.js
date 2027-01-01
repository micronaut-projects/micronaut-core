// A function that defines the objects on the global object where they are missing. It takes what gives the variables
// of the environment, as names and values in turn, the platform and the architecture as Node.js names them, the
// identifier of the process, the working directory, and what reports an error that nothing catches.
(function (environment, platform, arch, pid, directory, report) {
    if (typeof globalThis.process === "undefined") {
        const process = {
            platform,
            arch,
            pid,
            cwd: () => directory,
            versions: Object.freeze(typeof Graal === "object" ? { graalvm: Graal.versionGraalVM } : {})
        };
        // The variables are read when they are first asked for, into an object of this context: what is assigned to
        // it is seen in this context and changes nothing of the JVM
        Object.defineProperty(process, "env", {
            enumerable: true,
            configurable: true,
            get() {
                const pairs = environment();
                const env = {};
                for (let i = 0; i < pairs.length; i += 2) {
                    env[pairs[i]] = pairs[i + 1];
                }
                Object.defineProperty(process, "env", { value: env, writable: true, enumerable: true, configurable: true });
                return env;
            },
            set(value) {
                Object.defineProperty(process, "env", { value, writable: true, enumerable: true, configurable: true });
            }
        });
        Object.defineProperty(process, Symbol.toStringTag, { value: "process", configurable: true });
        Object.defineProperty(globalThis, "process", { value: process, writable: true, configurable: true, enumerable: false });
    }
    if (typeof globalThis.self === "undefined") {
        Object.defineProperty(globalThis, "self", { value: globalThis, writable: true, configurable: true, enumerable: false });
    }
    if (typeof globalThis.navigator === "undefined") {
        const navigator = {};
        Object.defineProperty(navigator, "userAgent", { value: "Micronaut (GraalJS)", enumerable: true });
        Object.defineProperty(navigator, Symbol.toStringTag, { value: "Navigator", configurable: true });
        Object.defineProperty(globalThis, "navigator", { value: navigator, writable: true, configurable: true, enumerable: false });
    }
    if (typeof globalThis.reportError === "undefined") {
        Object.defineProperty(globalThis, "reportError", {
            value: (error) => {
                report(error);
            },
            writable: true,
            configurable: true,
            enumerable: false
        });
    }
})

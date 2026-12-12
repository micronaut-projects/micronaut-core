// A function that puts the console on the global object. It takes what logs a message at a level with a logger, what
// tells whether a level is on for a logger, what gives the module node:util, whose functions write the arguments,
// what returns the milliseconds since the context was created, what finds a logger by its name, and what logs a line
// with fields. A logger is a number here: 0 is the one of the console itself.
(function (write, enabled, util, elapsed, logger, line) {
    const ERROR = 0;
    const WARN = 1;
    const INFO = 2;
    const DEBUG = 3;
    const TRACE = 4;
    let functions;
    // the logger of the module whose console is being called
    let current = 0;
    let indent = "";
    const counts = new Map();
    const timers = new Map();
    // the source a frame of a stack is in, as "    at name (source:line:column)" has it, and the one of this script
    const where = (frame) => /^\s*at .*?\(?([^()]+):\d+:\d+\)?$/.exec(frame)?.[1];
    const SELF = where(String(new Error().stack).split("\n")[1] ?? "");
    const emit = (level, message) => {
        write(level, indent === "" ? message : message.split("\n").map((part) => indent + part).join("\n"), current);
    };
    const text = (args) => {
        functions ??= util();
        return functions.format(...args);
    };
    const at = (level) => (...args) => {
        if (enabled(level, current)) {
            emit(level, text(args));
        }
    };
    const label = (given) => given === undefined ? "default" : String(given);
    const log = at(INFO);
    const passed = (name, args) => {
        const started = timers.get(name);
        if (started === undefined) {
            emit(WARN, "Warning: No such label '" + name + "' for console.time" + (args === null ? "End" : "Log") + "()");
            return;
        }
        const milliseconds = elapsed() - started;
        const time = milliseconds >= 1000 ? (milliseconds / 1000).toFixed(3) + "s" : milliseconds.toFixed(3) + "ms";
        log(name + ": " + time, ...(args ?? []));
    };
    const console = {
        log,
        info: at(INFO),
        debug: at(DEBUG),
        warn: at(WARN),
        error: at(ERROR),
        dirxml: log,
        table: log,
        trace(...args) {
            if (enabled(TRACE, current)) {
                // the stack from the caller on: the frames of this script, which are trace and the console of a module, are left out
                const lines = String(new Error().stack).split("\n").slice(1);
                let first = SELF === undefined ? 1 : 0;
                while (SELF !== undefined && first < lines.length && where(lines[first]) === SELF) {
                    first++;
                }
                const frames = lines.slice(first).join("\n");
                emit(TRACE, "Trace" + (args.length > 0 ? ": " + text(args) : "") + (frames.length > 0 ? "\n" + frames : ""));
            }
        },
        dir(value, options) {
            if (enabled(INFO, current)) {
                functions ??= util();
                emit(INFO, functions.inspect(value, { customInspect: false, ...options }));
            }
        },
        assert(condition, ...args) {
            if (!condition && enabled(ERROR, current)) {
                emit(ERROR, "Assertion failed" + (args.length > 0 ? ": " + text(args) : ""));
            }
        },
        count(given) {
            const name = label(given);
            counts.set(name, (counts.get(name) ?? 0) + 1);
            log(name + ": " + counts.get(name));
        },
        countReset(given) {
            counts.delete(label(given));
        },
        group(...args) {
            if (args.length > 0) {
                log(...args);
            }
            indent += "  ";
        },
        groupEnd() {
            indent = indent.slice(2);
        },
        time(given) {
            const name = label(given);
            if (timers.has(name)) {
                emit(WARN, "Warning: Label '" + name + "' already exists for console.time()");
            } else {
                timers.set(name, elapsed());
            }
        },
        timeEnd(given) {
            passed(label(given), null);
            timers.delete(label(given));
        },
        timeLog(given, ...args) {
            passed(label(given), args);
        },
        clear() {
        },
        timeStamp() {
        },
        profile() {
        },
        profileEnd() {
        }
    };
    console.groupCollapsed = console.group;
    Object.defineProperty(console, Symbol.toStringTag, { value: "console", configurable: true });
    Object.defineProperty(globalThis, "console", { value: console, writable: true, configurable: true, enumerable: false });
    // The console of a module: each method names the logger of the module and calls the method the console
    // of the global object has by then, which a test may have replaced.
    const methods = Object.keys(console);
    const consoles = new Map();
    Object.defineProperty(globalThis, "__micronautConsole", { value: (name) => {
        let own = consoles.get(name);
        if (own === undefined) {
            const named = logger(name);
            own = {};
            for (const method of methods) {
                own[method] = (...args) => {
                    const prior = current;
                    current = named;
                    try {
                        return globalThis.console[method](...args);
                    } finally {
                        current = prior;
                    }
                };
            }
            Object.defineProperty(own, Symbol.toStringTag, { value: "console", configurable: true });
            consoles.set(name, own);
        }
        return own;
    } });
    Object.defineProperty(globalThis, "__micronautLog", { value: Object.freeze({ logger, enabled, line }) });
})

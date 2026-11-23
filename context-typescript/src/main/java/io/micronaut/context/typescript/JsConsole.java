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
package io.micronaut.context.typescript;

import io.micronaut.core.annotation.Internal;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.helpers.NOPLoggerFactory;

/**
 * The {@code console} of an event loop, which logs with SLF4J: what an application writes to its console goes where
 * the rest of its log goes, with the time and the thread the logging of the application gives each line. The engine's
 * own console writes to standard output, and stays where SLF4J has nothing to log with.
 *
 * <p>One logger takes everything, {@value #LOGGER}: {@code console.error} and a failed {@code console.assert} log
 * at {@code ERROR}, {@code console.warn} at {@code WARN}, {@code console.debug} at {@code DEBUG},
 * {@code console.trace} at {@code TRACE} with the stack, and the others at {@code INFO}. The arguments are written
 * as {@code util.format} of Node.js writes them, and nothing is formatted for a level that is off.</p>
 */
@Internal
final class JsConsole {

    /**
     * The name of the logger. It is none of the framework's own, which an application often turns down.
     */
    static final String LOGGER = "micronaut.typescript.console";

    /**
     * A function that puts the console on the global object. It takes what logs a message at a level, what tells
     * whether a level is on, what gives the module {@code node:util}, whose functions write the arguments, and what
     * returns the milliseconds since the context was created.
     */
    static final String SOURCE = """
        (function (write, enabled, util, elapsed) {
            const ERROR = 0;
            const WARN = 1;
            const INFO = 2;
            const DEBUG = 3;
            const TRACE = 4;
            let functions;
            let indent = "";
            const counts = new Map();
            const timers = new Map();
            const emit = (level, message) => {
                write(level, indent === "" ? message : message.split("\\n").map((line) => indent + line).join("\\n"));
            };
            const text = (args) => {
                functions ??= util();
                return functions.format(...args);
            };
            const at = (level) => (...args) => {
                if (enabled(level)) {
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
                    if (enabled(TRACE)) {
                        const frames = String(new Error().stack).split("\\n").slice(2).join("\\n");
                        emit(TRACE, "Trace" + (args.length > 0 ? ": " + text(args) : "") + (frames.length > 0 ? "\\n" + frames : ""));
                    }
                },
                dir(value, options) {
                    if (enabled(INFO)) {
                        functions ??= util();
                        emit(INFO, functions.inspect(value, { customInspect: false, ...options }));
                    }
                },
                assert(condition, ...args) {
                    if (!condition && enabled(ERROR)) {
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
        })
        """;

    private static final Logger LOG = LoggerFactory.getLogger(LOGGER);

    private JsConsole() {
    }

    /**
     * @return Whether SLF4J has something to log with. Without it the console of the engine stays, so that what an
     *     application writes is not lost.
     */
    static boolean isAvailable() {
        return !(LoggerFactory.getILoggerFactory() instanceof NOPLoggerFactory);
    }

    /**
     * @param level A level of the console: 0 for an error, 1 for a warning, 2 for information, 3 for debugging and
     *     4 for a trace
     * @return Whether the logger logs at that level
     */
    static boolean isEnabled(int level) {
        return switch (level) {
            case 0 -> LOG.isErrorEnabled();
            case 1 -> LOG.isWarnEnabled();
            case 2 -> LOG.isInfoEnabled();
            case 3 -> LOG.isDebugEnabled();
            default -> LOG.isTraceEnabled();
        };
    }

    /**
     * @param level The level, as {@link #isEnabled(int)} takes it
     * @param message What to log
     */
    static void log(int level, String message) {
        switch (level) {
            case 0 -> LOG.error(message);
            case 1 -> LOG.warn(message);
            case 2 -> LOG.info(message);
            case 3 -> LOG.debug(message);
            default -> LOG.trace(message);
        }
    }
}

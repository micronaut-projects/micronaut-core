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
import org.graalvm.polyglot.Value;
import org.graalvm.polyglot.proxy.ProxyExecutable;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.helpers.NOPLoggerFactory;
import org.slf4j.spi.LoggingEventBuilder;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The {@code console} of an event loop, which logs with SLF4J: what an application writes to its console goes where
 * the rest of its log goes, with the time and the thread the logging of the application gives each line. The engine's
 * own console writes to standard output, and stays where SLF4J has nothing to log with.
 *
 * <p>{@code console.error} and a failed {@code console.assert} log at {@code ERROR}, {@code console.warn} at
 * {@code WARN}, {@code console.debug} at {@code DEBUG}, {@code console.trace} at {@code TRACE} with the stack, and
 * the others at {@code INFO}. The arguments are written as {@code util.format} of Node.js writes them, and nothing
 * is formatted for a level that is off.</p>
 *
 * <p>A module of the application has a console of its own, which the build has it import: its logger is named after
 * the module, {@code shop.orders} for {@code shop/orders.ts}, so that a level is set for a part of an application.
 * Such a console calls the method of the console of the global object, whichever function is there by then: what a
 * test puts in the place of {@code console.error} is called by every module. Everything else, the package of npm
 * and the test file, logs with {@value #LOGGER}.</p>
 *
 * <p>The same loggers take the lines of a {@code Logger} of the module {@code micronaut}, which gives a line fields:
 * each is a key and a value of the logging event, which an encoder that writes JSON writes as a property.</p>
 */
@Internal
final class JsConsole {

    /**
     * The name of the logger. It is none of the framework's own, which an application often turns down.
     */
    static final String LOGGER = "micronaut.typescript.console";

    /**
     * The function of a context that gives the console of a module, by the name of its logger.
     */
    static final String MODULE_CONSOLE = "__micronautConsole";

    /**
     * What a context has for a {@code Logger} of the module {@code micronaut}: an object with what finds a logger
     * by its name, what tells whether a level is on for it, and what logs a line with its fields and its error.
     */
    static final String LOG = "__micronautLog";

    /**
     * A function that puts the console on the global object. It takes what logs a message at a level with a logger,
     * what tells whether a level is on for a logger, what gives the module {@code node:util}, whose functions write
     * the arguments, what returns the milliseconds since the context was created, what finds a logger by its name,
     * and what logs a line with fields. A logger is a number here: 0 is the one of the console itself.
     */
    static final String SOURCE = """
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
            const emit = (level, message) => {
                write(level, indent === "" ? message : message.split("\\n").map((part) => indent + part).join("\\n"), current);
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
                        const frames = String(new Error().stack).split("\\n").slice(2).join("\\n");
                        emit(TRACE, "Trace" + (args.length > 0 ? ": " + text(args) : "") + (frames.length > 0 ? "\\n" + frames : ""));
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
        """;

    // an object is written into a field of a line as maps and lists to this depth, and as its text beyond it
    private static final int DEPTH = 6;
    private static final Logger CONSOLE = LoggerFactory.getLogger(LOGGER);

    private JsConsole() {
    }

    /**
     * Puts the console on the global object of a context, with what a {@code Logger} of the module
     * {@code micronaut} logs with.
     *
     * @param install What {@link #SOURCE} evaluates to in the context
     * @param util What gives the module {@code node:util} of the context
     * @param created When the context was created, in nanoseconds
     */
    static void install(Value install, ProxyExecutable util, long created) {
        // the loggers the context has asked for, each known to it by its place here
        List<Logger> loggers = new ArrayList<>();
        loggers.add(CONSOLE);
        Map<String, Integer> places = new LinkedHashMap<>();
        install.executeVoid(
            (ProxyExecutable) arguments -> {
                log(arguments[0].asInt(), loggers.get(place(arguments, 2)), arguments[1].asString());
                return null;
            },
            (ProxyExecutable) arguments -> isEnabled(arguments[0].asInt(), loggers.get(place(arguments, 1))),
            util,
            (ProxyExecutable) arguments -> (System.nanoTime() - created) / 1_000_000d,
            (ProxyExecutable) arguments -> places.computeIfAbsent(arguments[0].asString(), name -> {
                loggers.add(LoggerFactory.getLogger(name));
                return loggers.size() - 1;
            }),
            (ProxyExecutable) arguments -> {
                line(arguments[0].asInt(), loggers.get(arguments[1].asInt()), arguments[2].asString(), arguments[3], arguments[4]);
                return null;
            });
    }

    private static int place(Value[] arguments, int index) {
        return arguments.length > index && arguments[index].fitsInInt() ? arguments[index].asInt() : 0;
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
     * @param logger The logger
     * @return Whether the logger logs at that level
     */
    static boolean isEnabled(int level, Logger logger) {
        return switch (level) {
            case 0 -> logger.isErrorEnabled();
            case 1 -> logger.isWarnEnabled();
            case 2 -> logger.isInfoEnabled();
            case 3 -> logger.isDebugEnabled();
            default -> logger.isTraceEnabled();
        };
    }

    /**
     * @param level The level, as {@link #isEnabled(int, Logger)} takes it
     * @param logger The logger
     * @param message What to log
     */
    static void log(int level, Logger logger, String message) {
        switch (level) {
            case 0 -> logger.error(message);
            case 1 -> logger.warn(message);
            case 2 -> logger.info(message);
            case 3 -> logger.debug(message);
            default -> logger.trace(message);
        }
    }

    // A line of a Logger: the fields are keys and values of the event, and the error is its cause
    private static void line(int level, Logger logger, String message, Value fields, Value error) {
        boolean fielded = fields.hasMembers() && !fields.getMemberKeys().isEmpty();
        if (!fielded && error.isNull()) {
            log(level, logger, message);
            return;
        }
        LoggingEventBuilder event = switch (level) {
            case 0 -> logger.atError();
            case 1 -> logger.atWarn();
            case 2 -> logger.atInfo();
            case 3 -> logger.atDebug();
            default -> logger.atTrace();
        };
        if (fielded) {
            for (String key : fields.getMemberKeys()) {
                event = event.addKeyValue(key, plain(fields.getMember(key), 0));
            }
        }
        if (!error.isNull()) {
            event = event.setCause(error.isHostObject() && error.asHostObject() instanceof Throwable thrown ? thrown : JsExceptions.rejection(error));
        }
        event.log(message);
    }

    // What a value of JavaScript is to an encoder of the log: a value of Java, a list or a map with the keys in order
    private static @Nullable Object plain(Value value, int depth) {
        if (value.isNull()) {
            return null;
        }
        if (value.isBoolean()) {
            return value.asBoolean();
        }
        if (value.isNumber()) {
            // a whole number is written as one: 17, and not 17.0
            return value.fitsInLong() ? (Object) value.asLong() : value.fitsInDouble() ? (Object) value.asDouble() : value.asBigInteger();
        }
        if (value.isString()) {
            return value.asString();
        }
        if (value.isHostObject()) {
            return value.asHostObject();
        }
        if (value.isInstant()) {
            Instant instant = value.asInstant();
            return instant;
        }
        if (depth >= DEPTH || value.canExecute() || value.isException()) {
            return value.toString();
        }
        if (value.hasArrayElements()) {
            List<@Nullable Object> list = new ArrayList<>();
            for (long i = 0; i < value.getArraySize(); i++) {
                list.add(plain(value.getArrayElement(i), depth + 1));
            }
            return list;
        }
        if (value.hasMembers()) {
            Map<String, @Nullable Object> map = new LinkedHashMap<>();
            for (String key : value.getMemberKeys()) {
                map.put(key, plain(value.getMember(key), depth + 1));
            }
            return map;
        }
        return value.toString();
    }
}

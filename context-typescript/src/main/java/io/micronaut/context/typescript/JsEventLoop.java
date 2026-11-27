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

import io.micronaut.context.polyglot.PolyglotValueConverter;
import io.micronaut.context.polyglot.TargetTypeMapping;
import io.micronaut.core.annotation.Experimental;
import io.micronaut.core.async.publisher.Publishers;
import io.micronaut.core.convert.ConversionService;
import io.micronaut.core.propagation.PropagatedContext;
import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.Engine;
import org.graalvm.polyglot.HostAccess;
import org.graalvm.polyglot.PolyglotException;
import org.graalvm.polyglot.Value;
import org.graalvm.polyglot.io.IOAccess;
import org.graalvm.polyglot.proxy.ProxyArray;
import org.graalvm.polyglot.proxy.ProxyExecutable;
import org.jspecify.annotations.Nullable;
import org.reactivestreams.Publisher;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * One JavaScript context and the single thread that runs it.
 *
 * <p>GraalJS refuses a context to two threads at once, so a context belongs to one event loop for its whole life:
 * the executor given to {@link #create} must run every task on the same thread, as a Netty {@code EventLoop} does.
 * The engine supplies promises and drains their jobs whenever a call from Java returns. Everything else an event
 * loop offers is installed here on top of the executor: timers, {@code setImmediate} and {@code queueMicrotask}, the
 * web APIs of {@link JsWebApis}, and
 * the conversion between promises and {@link CompletionStage}s, which hops back to the loop when a stage completes
 * on another thread.</p>
 *
 * <p>A worker context is the exception to the single thread. It is everything an event loop is, on the threads of an
 * executor: one of them is in it at a time, for a call that may block, and the next call may be made by another. What
 * says which thread runs a context is therefore not the thread it was created on but the one that has entered it,
 * which for an event loop is the same thread for its whole life.</p>
 */
@Experimental
public final class JsEventLoop implements AutoCloseable {

    // the prefix of the member an @EveryLoop method is kept as, which the run time calls on every loop
    static final String EVERY_LOOP_PREFIX = "__micronautEveryLoop$";
    private static final Object[] NO_ARGUMENTS = new Object[0];
    private static final ThreadLocal<@Nullable JsEventLoop> CURRENT = new ThreadLocal<>();
    // A blocking call of Java gets a virtual thread of its own
    private static final Executor VIRTUAL_THREADS = Thread::startVirtualThread;
    private static final ClassValue<Boolean> PUBLISHER = new ClassValue<>() {
        @Override
        protected Boolean computeValue(Class<?> type) {
            return Publishers.isConvertibleToPublisher(type);
        }
    };
    // A publisher of one item at most, such as a Mono: awaited like a stage. One of many items is only iterated,
    // because a promise resolved with an awaitable takes its value, and a stream returned from an async function
    // would silently become its first item
    private static final ClassValue<Boolean> SINGLE_PUBLISHER = new ClassValue<>() {
        @Override
        protected Boolean computeValue(Class<?> type) {
            return Publishers.isConvertibleToPublisher(type) && (Publishers.isSingle(type) || Publishers.isCompletable(type));
        }
    };
    // The name of the function the build writes into a module where a class extends a Java class: the class extends
    // what the function returns
    private static final String JAVA_BASE_FUNCTION = "__micronautJavaBase";
    private static final String ADOPT_FUNCTION = "__micronautAdopt";
    // The name of the function the build writes at the start of every catch block: what was caught goes through it
    private static final String CAUGHT_FUNCTION = "__micronautCaught";
    // what an await of a publisher of one result goes through, which the build writes into the module
    private static final String SINGLE_FUNCTION = "__micronautSingle";
    // what the build writes into a function that waits, see JsPropagation
    private static final String CONTEXT_FUNCTION = "__micronautContext";
    private static final String RESUME_FUNCTION = "__micronautResume";
    private static final String VALUE_FUNCTION = "__micronautValue";
    private static final String STORE_KEY_FUNCTION = "__micronautStoreKey";
    private static final String STORE_RUN_FUNCTION = "__micronautStoreRun";
    private static final String STORE_GET_FUNCTION = "__micronautStoreGet";
    private static final String RUN_IN_FUNCTION = "__micronautRunIn";
    private static final String CHECK_FAILED_FUNCTION = "__micronautCheckFailed";
    private static final String REJECTION_HANDLERS = """
        (caught) => {
            const original = Promise.prototype.then;
            Object.defineProperty(Promise.prototype, "then", {
                configurable: true,
                writable: true,
                value: function then(onFulfilled, onRejected) {
                    return Reflect.apply(original, this, [onFulfilled, typeof onRejected === "function" ? (reason) => onRejected(caught(reason)) : onRejected]);
                }
            });
        }
        """;
    // what the build calls with the prototype of a class and the methods it marks @EveryLoop, and the prefix of the
    // member each such method is kept as, which the run time calls on every loop
    private static final String EVERY_LOOP_FUNCTION = "__micronautEveryLoop";
    private static final String EVERY_LOOP = """
        (javaOf, everyStatic) => (prototype, names, type, staticNames, module, exportName) => {
            const keep = (target, name, replace) => {
                const original = target[name];
                const kept = "__micronautEveryLoop$" + name;
                if (typeof original !== "function" || Object.hasOwn(target, kept)) {
                    return;
                }
                Object.defineProperty(target, kept, { value: original, configurable: true });
                Object.defineProperty(target, name, { configurable: true, writable: true, value: replace(original, kept) });
            };
            // The method is read where it is kept each time, and not held: a development mode gives the class another
            // one there when the source is edited
            for (const name of names) {
                // through the Java object of the bean, whose method calls every loop
                keep(prototype, name, (original, kept) => function (...args) {
                    const java = javaOf(this);
                    return java === null || java === undefined ? prototype[kept].apply(this, args) : java[name](...args);
                });
            }
            for (const name of staticNames || []) {
                // through what calls the static methods of the class, which calls every loop
                keep(type, name, (original, kept) => function (...args) {
                    const handled = everyStatic(module, exportName, kept, type[kept].constructor.name === "AsyncFunction", args);
                    return handled === false ? type[kept].apply(this, args) : handled;
                });
            }
        }
        """;
    private static final String PROTOTYPE = "prototype";
    // What patches a module that is running, where a development mode has the modules hand over their scope: a
    // module registers what evaluates in its scope, and a patch is a script that is evaluated there. The script gives
    // a class the methods of a class that was evaluated beside it. A method the run time calls on every loop is
    // kept beside what calls it there, and the new one takes that place.
    private static final String MODULE_PATCHES = """
        (function () {
            const scopes = new Map();
            const kept = "__micronautEveryLoop$";
            const give = (to, from, skipped) => {
                for (const key of Reflect.ownKeys(from)) {
                    if (skipped.includes(key)) {
                        continue;
                    }
                    const descriptor = Object.getOwnPropertyDescriptor(from, key);
                    if (typeof key === "string" && Object.hasOwn(to, kept + key)) {
                        Object.defineProperty(to, kept + key, { value: descriptor.value, configurable: true });
                    } else {
                        Object.defineProperty(to, key, descriptor);
                    }
                }
            };
            // what a module calls with what evaluates in its scope: the script is read from the function, so that
            // evaluating it adds no name to the scope
            const register = (path, scope) => { scopes.set(path, scope); };
            globalThis.__micronautModule = register;
            // what a class extends: null where it extends null, which leaves it the prototype of every function
            globalThis.__micronautPatchBase = (type) => {
                const base = Object.getPrototypeOf(type);
                return base === Function.prototype ? null : base;
            };
            globalThis.__micronautPatchClass = (type, patched) => {
                give(type.prototype, patched.prototype, ["constructor"]);
                give(type, patched, ["prototype", "length", "name"]);
            };
            return (path, script) => {
                const scope = scopes.get(path);
                if (scope === undefined) {
                    return false;
                }
                register.script = script;
                try {
                    scope();
                } finally {
                    register.script = undefined;
                }
                return true;
            };
        })()
        """;

    // The Java object that stands for a JavaScript object is kept beside the object and not in it: the object is
    // left as the application made it, a frozen one too, and what is kept goes when the object does.
    private static final String JAVA_OBJECTS = """
        (function () {
            const known = new WeakMap();
            return {
                get(object) {
                    return object === null || typeof object !== "object" ? undefined : known.get(object);
                },
                set(object, java) {
                    if (!known.has(object)) {
                        known.set(object, java);
                    }
                },
            };
        })()
        """;
    // The prototype that stands for the Java class is the last one before that of Object
    private static final String JAVA_TIE = """
        (function () {
            const JAVA = Symbol.for("micronaut.java");
            return function (instance, java, methods, prefix, converted) {
                if (instance[JAVA] === undefined) {
                    Object.defineProperty(instance, JAVA, { value: java });
                }
                // name/4 says that an overload of four parameters takes varargs, name#3 that one of three does
                // not: a call that matches no fixed overload gives what is beyond the last but one parameter of a
                // varargs overload as the array the Java method of the bridge takes
                const fixed = new Map();
                const varargs = new Map();
                for (const entry of methods) {
                    const at = Math.max(entry.lastIndexOf("/"), entry.lastIndexOf("#"));
                    if (at > 0) {
                        const target = entry[at] === "/" ? varargs : fixed;
                        const name = entry.substring(0, at);
                        target.set(name, [...(target.get(name) ?? []), Number(entry.substring(at + 1))]);
                    }
                }
                const pack = (name, args) => {
                    const counts = varargs.get(name);
                    if (counts === undefined || (fixed.get(name) ?? []).includes(args.length)) {
                        return args;
                    }
                    for (const count of counts) {
                        const last = args[count - 1];
                        const given = args.length === count && (Array.isArray(last) || (last != null && typeof last === "object" && "length" in last && !(typeof last === "string")));
                        if (args.length >= count - 1 && !given) {
                            return [...args.slice(0, count - 1), args.slice(count - 1)];
                        }
                    }
                    return args;
                };
                let base = Object.getPrototypeOf(instance);
                for (let next = Object.getPrototypeOf(base); next !== null && next !== Object.prototype; next = Object.getPrototypeOf(next)) {
                    base = next;
                }
                for (const name of methods) {
                    if (name.includes("/") || name.includes("#")) {
                        continue;
                    }
                    if (!Object.prototype.hasOwnProperty.call(base, name)) {
                        Object.defineProperty(base, name, {
                            value: function (...args) {
                                return converted(this[JAVA][prefix + name](...pack(name, args)));
                            },
                            writable: true,
                            configurable: true,
                        });
                    }
                }
            };
        })()
        """;
    // What stands for a bean that a proxy stands in front of, as that of a refreshable bean: every use of it goes to
    // the object the bean has at that moment, so that it follows the bean when the bean is created again
    private static final String FOLLOWING = """
        (current, advised) => new Proxy({}, {
            get(ignored, key) {
                const call = typeof key === "string" ? advised(key) : null;
                if (call !== null && call !== undefined) {
                    return call;
                }
                const target = current();
                const value = Reflect.get(target, key, target);
                return typeof value === "function" ? value.bind(target) : value;
            },
            set(ignored, key, value) {
                const target = current();
                return Reflect.set(target, key, value, target);
            },
            has(ignored, key) {
                return Reflect.has(current(), key);
            },
            // what the engine looks at before Java calls a method by its name
            getOwnPropertyDescriptor(ignored, key) {
                const target = current();
                return Reflect.has(target, key) ? { value: this.get(ignored, key), writable: true, enumerable: Object.hasOwn(target, key), configurable: true } : undefined;
            },
            getPrototypeOf() {
                return Reflect.getPrototypeOf(current());
            },
        })
        """;
    // The method an object has from its class, where the object was given another under the same name
    private static final String INHERITANCE = """
        ({
            has(instance, name) {
                return typeof Object.getPrototypeOf(instance)[name] === "function";
            },
            call(instance, name, ...args) {
                return Object.getPrototypeOf(instance)[name].apply(instance, args);
            },
        })
        """;
    // What is known of the class of an object, by the prototype of the object. Called with an object, it answers the
    // mapping of its class, false for an object of no class that has one, and nothing where no object of that
    // prototype was asked about yet. Called with an answer as well, it keeps the answer. A WeakMap keeps a prototype
    // no longer than the loop has objects of it.
    private static final String CLASS_MAPPINGS = """
        (() => {
            const known = new WeakMap();
            return (value, answer) => {
                const prototype = Object.getPrototypeOf(value);
                if (prototype === null) {
                    return false;
                }
                if (answer === undefined) {
                    return known.get(prototype);
                }
                known.set(prototype, answer);
            };
        })()
        """;
    // GraalJS gives a Java object a prototype of its own, which is where a member the object does not have is looked
    // up. There are two: one for a Java object that implements a functional interface, which JavaScript sees as a
    // function and which some publishers of Reactor are, and one for any other. A `then` there makes a stage awaitable whichever Java call returned it, and an async iterator makes a
    // publisher the subject of `for await`. Both are getters that answer undefined for any other Java object, so
    // that only stages and publishers are awaitable or iterable. Objects of JavaScript itself are not touched.
    private static final String JAVA_INTEROP = """
        (samples, isAwaitable, toPromise, isPublisher, subscribe, isStandIn, standsFor, readElsewhere) => {
            const iterate = (publisher) => () => {
                const subscription = subscribe(publisher);
                return {
                    next: () => new Promise((resolve, reject) => subscription.request(
                        (value) => resolve({ value, done: false }),
                        () => resolve({ value: undefined, done: true }),
                        reject)),
                    return: (value) => {
                        subscription.cancel();
                        return Promise.resolve({ value, done: true });
                    },
                    [Symbol.asyncIterator]() {
                        return this;
                    }
                };
            };
            let installed = 0;
            for (const sample of samples) {
                const prototype = Object.getPrototypeOf(sample);
                if (prototype === null || prototype === Object.prototype || prototype === Function.prototype || Object.hasOwn(prototype, 'then')) {
                    continue;
                }
                Object.defineProperty(prototype, 'then', {
                    configurable: true,
                    get() {
                        if (!isAwaitable(this)) {
                            return undefined;
                        }
                        const awaitable = this;
                        return (onFulfilled, onRejected) => toPromise(awaitable).then(onFulfilled, onRejected);
                    }
                });
                Object.defineProperty(prototype, Symbol.asyncIterator, {
                    configurable: true,
                    get() {
                        return isPublisher(this) ? iterate(this) : undefined;
                    }
                });
                // A member the Java object does not have is looked up here next. Where the Java object is the copy
                // of an object of a data class, or the Java object of a bean, which a Java method handed over as it
                // is, the member is read from the object TypeScript has for it: response.body().title reads the
                // title, though the body arrived as Java has it. The engine asks only when it reads: an assignment
                // goes to the Java object, which refuses it.
                Object.setPrototypeOf(prototype, new Proxy(Object.getPrototypeOf(prototype), {
                    get(target, key, receiver) {
                        if (typeof key === 'string' && isStandIn(receiver)) {
                            const object = standsFor(receiver);
                            if (object === null || object === undefined) {
                                // the one object of the bean lives on another loop, which reads the field
                                return readElsewhere(receiver, key);
                            }
                            const member = object[key];
                            return typeof member === 'function' ? member.bind(object) : member;
                        }
                        return Reflect.get(target, key, receiver);
                    }
                }));
                installed++;
            }
            return installed;
        }
        """;

    // Reactor gives its publishers a method named `then`, which takes another publisher. JavaScript takes any object
    // with a callable `then` for a promise and calls it with two functions, so that awaiting a Mono, or returning a
    // Flux from an async function, fails on the number of arguments. The members of the two types are therefore kept
    // from JavaScript, which awaits a Mono and iterates a Flux and leaves their operators to Java.
    private static final List<String> OPAQUE_TYPES = List.of("reactor.core.publisher.Mono", "reactor.core.publisher.Flux");
    private static final HostAccess DEFAULT_HOST_ACCESS = hostAccess(List.of());

    private final ScheduledExecutorService executor;
    // what other threads hand this loop while it waits for another loop, which it runs as it waits
    private final Object waiting = new Object();
    private final java.util.ArrayDeque<Runnable> handedWhileWaiting = new java.util.ArrayDeque<>();
    // how many waits the loop is in, one inside the other: written under the lock, and read without it by a thread
    // that hands a task over, which takes the lock only where the loop waits
    private volatile int waits;
    private final JsModuleFileSystem modules;
    private final Context context;
    private final Engine engine;
    private final HostAccess hostAccess;
    // the contexts created beside the one of the application, closed with the loop
    private final List<Context> ownedContexts = new ArrayList<>();
    private @Nullable Context bridge;
    // what the loop is called where a thread is told that it is not the one: by its thread, or as the worker it is
    private final String name;
    private final int index;
    private final Executor blockingExecutor;
    private final Value promiseFactory;
    private final Value asyncIterator;
    private final Value asyncIterable;
    private final Value objectOf;
    private final Value instanceOf;
    private final Value arrayFactory;
    private final Value undefined;
    private final Value objectFactory;
    private final Value mapFactory;
    private final Value bigIntFactory;
    private final Value setFactory;
    // the classes the generated types create objects of, by the module and the name they are exported with
    private final Map<String, Value> exported = new HashMap<>();
    // the one copy the loop has of each shared object, of a class the configuration is bound to, by the Java object
    private final Map<Object, Value> sharedData = new IdentityHashMap<>();
    // the functions that make the Java copy of an object of a data class in JavaScript, by the type's JsDataCopy
    private final IdentityHashMap<JsDataCopy, Value> dataCopies = new IdentityHashMap<>();
    private volatile @Nullable Set<Object> sharedByGroup;
    private volatile @Nullable JsEventLoopGroup group;
    // the class Micronaut is creating an object of, where that class extends a Java class
    private @Nullable Value creating;
    private volatile List<JsJavaBaseMapping<?>> javaBases = List.of();
    // the classes that extend a class compiled before them, by the Java type of that class, the most derived first
    private volatile Map<Class<?>, List<JsClassMapping<?>>> laterSubclasses = Map.of();
    private final Map<Value, Optional<JsJavaBaseMapping<?>>> adopters = new HashMap<>();
    // reads and writes the Java object a JavaScript object carries, evaluated when first needed
    private @Nullable Value javaObjects;
    // ties an object of a class that extends a Java class to its Java object, evaluated when first needed
    private @Nullable Value javaTie;
    // makes the object that follows a bean behind a proxy, evaluated when first needed
    private @Nullable Value following;
    // reaches the methods an object has from its class, evaluated when first needed
    private @Nullable Value inheritance;
    // the copies made of data that Java handed over as it is, by the Java object, for as long as that is held
    private final Map<Object, Object> standIns = new java.util.WeakHashMap<>();
    // answers the mapping of the class an object was handed to Java as, evaluated when first needed
    private @Nullable Value classMappings;
    private final Map<Integer, ScheduledFuture<?>> timers = new HashMap<>();
    private int lastTimer;
    private volatile Consumer<Throwable> uncaughtErrorHandler = Throwable::printStackTrace;
    // evaluates a script in the scope of a module of this context, where the modules can be patched
    private @Nullable Value modulePatcher;

    private JsEventLoop(Engine engine, ScheduledExecutorService executor, JsModuleFileSystem modules, HostAccess hostAccess, int index, Executor blockingExecutor, @Nullable String name) {
        this.executor = executor;
        this.modules = modules;
        this.index = index;
        this.blockingExecutor = blockingExecutor;
        this.name = name != null ? name : "its event loop thread [" + Thread.currentThread().getName() + "]";
        this.engine = engine;
        this.hostAccess = hostAccess;
        Context.Builder builder = Context.newBuilder("js")
            .engine(engine)
            .allowIO(IOAccess.newBuilder().fileSystem(modules).build())
            .allowHostAccess(hostAccess)
            // every class by default, or those the build listed: what the configuration says, see JsAccess
            .allowHostClassLookup(modules.access()::allowsHostClass)
            .option("js.esm-eval-returns-exports", "true");
        ClassLoader application = modules.classLoader();
        if (application != null) {
            // a Java type a module names is one of the application, whichever thread the loop was created on
            builder.hostClassLoader(application);
        }
        this.context = builder.build();
        this.promiseFactory = context.eval("js", "(register) => new Promise((resolve, reject) => { register(resolve, reject); })");
        this.asyncIterator = context.eval("js", "(value) => value != null && typeof value[Symbol.asyncIterator] === 'function' ? value[Symbol.asyncIterator]() : null");
        this.asyncIterable = context.eval("js", "(value) => value != null && typeof value[Symbol.asyncIterator] === 'function'");
        this.objectOf = context.eval("js", "(prototype) => Object.create(prototype)");
        this.instanceOf = context.eval("js", "(value, type) => value instanceof type");
        this.arrayFactory = context.eval("js", "() => []");
        this.undefined = context.eval("js", "undefined");
        this.objectFactory = context.eval("js", "() => ({})");
        this.mapFactory = context.eval("js", "() => new Map()");
        this.bigIntFactory = context.eval("js", "text => BigInt(text)");
        this.setFactory = context.eval("js", "() => new Set()");
        Value installed = context.eval("js", JAVA_INTEROP).execute(
            ProxyArray.fromArray(new Object(), (Runnable) () -> { }),
            (ProxyExecutable) arguments -> isAwaitable(arguments[0]),
            (ProxyExecutable) arguments -> awaitableToPromise(arguments[0]),
            (ProxyExecutable) arguments -> isPublisher(arguments[0]),
            (ProxyExecutable) arguments -> JsPublisherIterator.subscribe(this, publisherOf(arguments[0])),
            (ProxyExecutable) arguments -> arguments[0].isHostObject()
                && (arguments[0].asHostObject() instanceof JsDataObject || arguments[0].asHostObject() instanceof JsBeanHolder),
            (ProxyExecutable) arguments -> standsFor(arguments[0].asHostObject()),
            (ProxyExecutable) arguments -> readElsewhere(arguments[0].asHostObject(), arguments[1].asString()));
        if (installed.asInt() == 0) {
            context.close();
            throw new IllegalStateException("GraalJS gives a Java object no prototype of its own: the option js.foreign-object-prototype must not be disabled");
        }
        CURRENT.set(this);
        installPlatform(context);
    }

    // What an event loop offers a context beyond the language: its timers, and the web APIs the engine leaves to
    // whoever embeds it. A timer runs its callback on the loop's thread, in the context the callback belongs to.
    private void installPlatform(Context target) {
        Value global = target.getBindings("js");
        global.putMember("setTimeout", (ProxyExecutable) arguments -> startTimer(arguments, false));
        global.putMember("setInterval", (ProxyExecutable) arguments -> startTimer(arguments, true));
        global.putMember("clearTimeout", (ProxyExecutable) this::clearTimer);
        global.putMember("clearInterval", (ProxyExecutable) this::clearTimer);
        global.putMember("setImmediate", (ProxyExecutable) this::setImmediate);
        target.eval("js", "globalThis.queueMicrotask = (callback) => { Promise.resolve().then(callback); };");
        if (modules.isPatchable() && target.equals(context)) {
            modulePatcher = target.eval("js", MODULE_PATCHES);
        }
        // Names the Java type of an annotation that TypeScript declares: the build writes the call into its module
        target.eval("js", "globalThis." + JsModuleFileSystem.JAVA_TYPE_MEMBER + " = (annotation, type) => { if (typeof annotation === 'function') { "
            + "Object.defineProperty(annotation, '" + JsModuleFileSystem.JAVA_TYPE_MEMBER + "', { get: () => Java.type(type), configurable: true }); "
            // it is the class of the annotation where Java takes one, and answers what TypeScript may ask a class
            + "annotation.getName = () => type; annotation.getSimpleName = () => type.substring(Math.max(type.lastIndexOf('.'), type.lastIndexOf('$')) + 1); } };");
        // What a class extends in place of a Java class, which JavaScript cannot extend: the build writes the call
        // into the module. A constructor with a prototype of its own, which creates an ordinary object and takes no
        // part in creating the Java object: that one exists before any JavaScript object does.
        // The constructor is where super() of such a class ends up. Where TypeScript wrote new, no Java object
        // exists yet, and the object is given one here.
        global.putMember(ADOPT_FUNCTION, (ProxyExecutable) arguments -> {
            adopt(arguments[0], arguments[1], arguments[2]);
            return null;
        });
        target.eval("js", "globalThis." + JAVA_BASE_FUNCTION + " = () => function (...args) { " + ADOPT_FUNCTION + "(this, new.target, args); };");
        // What a catch block caught. A Java method that throws hands JavaScript the Java exception, whatever it is.
        // The exception of an error class of TypeScript stands for an error: the one that was thrown, if it was
        // thrown on this loop, and otherwise a new error of the class. Anything else is what it was.
        global.putMember(CAUGHT_FUNCTION, (ProxyExecutable) arguments -> {
            Value caught = arguments[0];
            if (caught.isHostObject() && caught.asHostObject() instanceof JsError error && target.equals(context)) {
                return JsConversions.toJs(this, error);
            }
            return caught;
        });
        // A handler of a rejected promise is no catch block, which the build writes the call into: so that it is given the
        // error of a class as a block is, a function handed to then for the rejection goes through the same call. A
        // handler given to catch is one, since catch calls then; an await is not, since a block catches what it throws (BL81)
        target.eval("js", REJECTION_HANDLERS).executeVoid(global.getMember(CAUGHT_FUNCTION));
        // What an await of a publisher of one result awaits: the build writes the call where the declarations say
        // the value is one, as what HttpClient.retrieve returns. A Java publisher is a promise of its first item;
        // anything else, such as the promise of an object a class is injected with, is what it was.
        global.putMember(SINGLE_FUNCTION, (ProxyExecutable) arguments -> {
            Value awaited = arguments[0];
            Object host = awaited.isHostObject() ? awaited.asHostObject() : null;
            if (target.equals(context) && host != null && !(host instanceof CompletionStage<?>) && Publishers.isConvertibleToPublisher(host)) {
                return toPromise(publisherOf(awaited));
            }
            return awaited;
        });
        // What the build writes into a function that waits, so that it goes on after each await with the context of
        // its own call, see JsPropagation: the context as the function begins, what brings it back, and a function
        // that answers its first argument, which is there for the order its arguments are evaluated in
        global.putMember(CONTEXT_FUNCTION, (ProxyExecutable) arguments -> JsPropagation.current());
        global.putMember(RESUME_FUNCTION, (ProxyExecutable) arguments -> JsPropagation.resume(arguments[0]));
        target.eval("js", "globalThis." + VALUE_FUNCTION + " = (value) => value;");
        // What the module node:async_hooks keeps a store with, see JsAsyncStorage
        global.putMember(STORE_KEY_FUNCTION, (ProxyExecutable) arguments -> JsAsyncStorage.key());
        global.putMember(STORE_RUN_FUNCTION, (ProxyExecutable) arguments -> JsAsyncStorage.run(arguments[0], arguments[1], arguments[2]));
        global.putMember(STORE_GET_FUNCTION, (ProxyExecutable) arguments -> JsAsyncStorage.get(arguments[0]));
        global.putMember(RUN_IN_FUNCTION, (ProxyExecutable) arguments -> JsAsyncStorage.runIn(arguments[0], arguments[1]));
        // What the module micronaut calls where a schema refuses what a parameter marked @Checked was given
        global.putMember(CHECK_FAILED_FUNCTION, (ProxyExecutable) arguments -> {
            throw JsConversions.refused(arguments[0], arguments[1], arguments[2]);
        });
        // What the build writes into a module whose class marks methods @EveryLoop: a call of one from JavaScript goes
        // to the Java object of the bean, which calls the method on every loop, as a call from Java does (BL21)
        global.putMember(EVERY_LOOP_FUNCTION, target.eval("js", EVERY_LOOP).execute((ProxyExecutable) arguments -> {
            Object java = target.equals(context) && isObject(arguments[0]) ? javaObjectOf(arguments[0]) : null;
            return java instanceof JsBeanHolder ? java : null;
        }, (ProxyExecutable) arguments -> {
            JsEventLoopGroup loops = target.equals(context) ? group() : null;
            if (loops == null) {
                return false;
            }
            JsBean statics = JsRuntime.statics(arguments[0].asString(), arguments[1].asString());
            Object[] given = new Object[(int) arguments[4].getArraySize()];
            for (int i = 0; i < given.length; i++) {
                Value argument = arguments[4].getArrayElement(i);
                given[i] = argument.isNull() ? null : argument.isHostObject() ? argument.asHostObject()
                    : argument.isString() || argument.isNumber() || argument.isBoolean() ? argument.as(Object.class) : argument;
            }
            if (arguments[3].asBoolean()) {
                return statics.callOnEveryLoopAsync(arguments[2].asString(), given);
            }
            statics.callOnEveryLoop(arguments[2].asString(), given);
            return null;
        }));
        long created = System.nanoTime();
        // one generator for each context, used on the loop's thread
        SecureRandom random = new SecureRandom();
        target.eval("js", JsWebApis.SOURCE).executeVoid(
            (ProxyExecutable) arguments -> (System.nanoTime() - created) / 1_000_000d,
            (ProxyExecutable) arguments -> arguments[0].asString().getBytes(StandardCharsets.UTF_8),
            (ProxyExecutable) arguments -> new String(arguments[0].isHostObject() && arguments[0].asHostObject() instanceof byte[] given ? given : toBytes(arguments[0]), StandardCharsets.UTF_8),
            (ProxyExecutable) arguments -> arguments[0].isHostObject() || arguments[0].isProxyObject(),
            (ProxyExecutable) arguments -> {
                byte[] bytes = new byte[arguments[0].asInt()];
                random.nextBytes(bytes);
                return bytes;
            });
        target.eval("js", JsUrls.SOURCE).executeVoid(
            (ProxyExecutable) arguments -> java.net.IDN.toASCII(arguments[0].asString(), java.net.IDN.ALLOW_UNASSIGNED));
        target.eval("js", JsFetch.SOURCE).executeVoid(
            (ProxyExecutable) arguments -> httpClient() != null,
            (ProxyExecutable) this::fetch,
            (ProxyExecutable) arguments -> arguments[0].asString().getBytes(StandardCharsets.UTF_8),
            (ProxyExecutable) arguments -> new String(toBytes(arguments[0]), StandardCharsets.UTF_8));
        target.eval("js", JsStreams.SOURCE).executeVoid();
        target.eval("js", JsCrypto.SOURCE).executeVoid((ProxyExecutable) JsCrypto::call);
        target.eval("js", JsProcess.SOURCE).executeVoid(
            (ProxyExecutable) arguments -> modules.access().environment(),
            JsProcess.platform(), JsProcess.arch(), ProcessHandle.current().pid(), System.getProperty("user.dir", "/"),
            (ProxyExecutable) arguments -> {
                uncaught(rejection(arguments.length == 0 ? null : arguments[0]));
                return null;
            });
        if (JsConsole.isAvailable()) {
            // the context of the application imports the module; another context of the loop has no modules, and runs its text
            JsConsole.install(target.eval("js", JsConsole.SOURCE),
                arguments -> target.equals(context) ? importModule(JsNodeModules.path("util").toString()) : target.eval(JsNodeModules.utilSource()), created);
        }
    }

    // The client that sends what this loop fetches, where the application has one
    private @Nullable JsHttpClient httpClient() {
        JsEventLoopGroup joined = group;
        JsHttpClient client = joined == null ? null : joined.httpClient();
        return client != null && client.isAvailable() ? client : null;
    }

    private Object fetch(Value... arguments) {
        JsHttpClient client = httpClient();
        if (client == null) {
            throw new IllegalStateException("The application has no HTTP client");
        }
        String[] headers = new String[Math.toIntExact(arguments[2].getArraySize())];
        for (int i = 0; i < headers.length; i++) {
            headers[i] = arguments[2].getArrayElement(i).asString();
        }
        // what the response settles continues with the propagated context of the call that fetches
        return client.send(this, arguments[0].asString(), arguments[1].asString(), headers, arguments[3].isNull() ? null : toBytes(arguments[3]), JsPropagation.listener(arguments[4]));
    }

    /**
     * Creates a second context that this loop owns, beside the one that holds the application. It shares the engine,
     * so code that both run is compiled once, and it has the timers and the web APIs of the loop, so what runs in it
     * can wait for a promise. It has nothing of the application: none of its modules and none of its objects. It
     * suits code that is kept apart from the beans, such as the components a page is rendered from.
     *
     * <p>Its access to Java objects is the one the application's context has: GraalVM takes one host access for all
     * contexts of an engine. Code that must be kept from Java objects altogether needs an engine of its own.</p>
     *
     * <p>The context is used on the loop's thread and closed with the loop. To be called on the loop's thread.</p>
     *
     * @param configure Sets what else the context may do, such as looking up Java classes. The engine and the host
     *     access are set, and that a module evaluates to its exports.
     * @return The context
     */
    public Context newContext(Consumer<Context.Builder> configure) {
        requireEventLoop();
        Context.Builder builder = Context.newBuilder("js")
            .engine(engine)
            .allowHostAccess(hostAccess)
            .option("js.esm-eval-returns-exports", "true");
        configure.accept(builder);
        Context created = builder.build();
        installPlatform(created);
        ownedContexts.add(created);
        return created;
    }

    /**
     * Builds the host access of the event loops of an engine.
     *
     * @param mappings How a JavaScript object handed to a Java method becomes the Java type the method declares
     * @return The host access, to create every event loop of the engine with
     */
    public static HostAccess hostAccess(Collection<? extends TargetTypeMapping<?>> mappings) {
        return hostAccess(mappings, List.of());
    }

    /**
     * Builds the host access of the event loops of an engine.
     *
     * @param mappings How a JavaScript object handed to a Java method becomes the Java type the method declares
     * @param functions The functional interfaces that a function is handed to, beside those of the JDK
     * @return The host access, to create every event loop of the engine with
     */
    @SuppressWarnings("unchecked")
    public static HostAccess hostAccess(Collection<? extends TargetTypeMapping<?>> mappings, Collection<? extends JsFunctionTypes> functions) {
        HostAccess.Builder builder = HostAccess.newBuilder(HostAccess.ALL);
        JsFunctions.register(builder, functions);
        for (Class<?> type : Publishers.getKnownReactiveTypes()) {
            if (OPAQUE_TYPES.contains(type.getName())) {
                builder.denyAccess(type);
            }
        }
        List<JsClassMapping<?>> classes = new ArrayList<>();
        for (TargetTypeMapping<?> mapping : mappings) {
            register(builder, mapping);
            if (mapping instanceof JsClassMapping<?> known) {
                classes.add(known);
            }
        }
        // Where a Java method declares no more than Object, a generic one for example, or the body of a response:
        // - an object of a data class is the Java type of that class, and not a view of the JavaScript object: what
        //   crosses is a copy, here as everywhere;
        // - what an async generator returns is a publisher, as it is where a method of a class returns it:
        //   HttpResponse.ok(lines());
        // - what has no class is a copy: a plain object and a Map as a map, an array as a list, each with what it
        //   holds copied the same way. A view of the JavaScript object would be good on this thread only, and only
        //   until the loop goes on.
        // - anything else arrives as the engine hands it over.
        // One mapping decides, in that order (BL132): the engine checks every mapping that targets Object for each
        // value of JavaScript handed to such a parameter, converting it for each, and a string or a Java object is
        // turned away by its first question.
        builder.targetTypeMapping(Value.class, Object.class, value -> objectPlan(classes, value) != ObjectPlan.NONE, value -> switch (objectPlan(classes, value)) {
            case DATA -> Objects.requireNonNull(classMapping(classes, value)).convert(value);
            case PUBLISHER -> JsFunctions.iterated(Objects.requireNonNull(CURRENT.get()), value);
            case COPY -> JsConversions.ANY.convert(value);
            case NONE -> value;
        });
        // A class of TypeScript that has a Java type is that type where a Java method takes a class, as the type of a
        // body: client.exchange(request, Person); and an annotation is its Java type, as annotation metadata is asked
        // for the value of one: metadata.stringValue(Named). One mapping again, for the same reason.
        builder.targetTypeMapping(Value.class, Class.class,
            value -> !value.isHostObject() && (javaType(classes, value) != null || annotationType(value) != null),
            value -> {
                Class<?> known = javaType(classes, value);
                return known != null ? known : annotationType(value);
            });
        // A collection of JavaScript is copied where a Java method takes a collection, with what it holds converted as
        // where it takes an Object: an array, or what can be iterated, as a list or a set, and a Map or a plain object
        // as a map. The
        // engine would hand over a view, good on this thread only, which a Set and a Map are not even that (BL101).
        for (Class<?> listed : List.of(List.class, Collection.class, Iterable.class)) {
            builder.targetTypeMapping(Value.class, (Class<Object>) listed, JsEventLoop::isIterated, value -> JsConversions.listOf(JsConversions.ANY).convert(value));
        }
        builder.targetTypeMapping(Value.class, Set.class, JsEventLoop::isIterated, value -> JsConversions.setOf(JsConversions.ANY).convert(value));
        builder.targetTypeMapping(Value.class, Map.class,
            value -> !value.isHostObject() && !value.isProxyObject() && (value.hasHashEntries() || isObject(value) && !value.hasArrayElements() && JsConversions.isCopiedUntyped(value)),
            value -> JsConversions.mapOf(JsConversions.ANY, JsConversions.ANY).convert(value));
        // A number that a float cannot hold exactly, as 0.1, is the nearest one where no overload takes a double
        builder.targetTypeMapping(Double.class, Float.class, null, Double::floatValue, HostAccess.TargetMappingPrecedence.LOWEST);
        // A Uint8Array or an array of numbers is copied where a Java method takes bytes. The engine does so itself
        // for numbers a byte holds, and refuses the others: 200 is a byte of a Uint8Array, and -56 to Java.
        builder.targetTypeMapping(Value.class, byte[].class, value -> !value.isHostObject() && value.hasArrayElements(), JsEventLoop::toBytes);
        // What an async generator returns is a publisher where a Java method takes one
        builder.targetTypeMapping(Value.class, Publisher.class, JsEventLoop::isAsyncIterable, value -> JsFunctions.iterated(Objects.requireNonNull(CURRENT.get()), value));
        // An error of JavaScript is an exception where a Java method takes one, as the cause of another: the
        // exception of its class where the class has one, and otherwise the one a call that threw it ends with
        for (Class<?> thrown : List.of(Throwable.class, Exception.class, RuntimeException.class)) {
            builder.targetTypeMapping(Value.class, (Class<Object>) thrown, value -> !value.isHostObject() && value.isException(), value -> {
                JsClassMapping<?> mapping = isObject(value) ? classMapping(classes, value) : null;
                if (mapping != null && mapping.convert(value) instanceof Throwable known) {
                    return known;
                }
                JsError error = new JsError(value.toString());
                error.micronautThrown(value);
                return error;
            });
        }
        return builder.build();
    }

    // An array of JavaScript, or what it can iterate that is no string, no Map and no object of Java
    private static boolean isIterated(Value value) {
        return !value.isHostObject() && !value.isProxyObject() && !value.isString() && (value.hasArrayElements() || value.hasIterator() && !value.hasHashEntries());
    }

    // What a value of JavaScript becomes where Java declares no more than Object
    private enum ObjectPlan { DATA, PUBLISHER, COPY, NONE }

    private static ObjectPlan objectPlan(List<JsClassMapping<?>> classes, Value value) {
        // a string, a number, a boolean and null have no members; a Java object, a view of one and a function are
        // handed over as they are
        if (!value.hasMembers() || value.isHostObject() || value.isProxyObject() || value.canExecute()) {
            return ObjectPlan.NONE;
        }
        if (!classes.isEmpty() && !value.hasArrayElements() && classMapping(classes, value) != null) {
            return ObjectPlan.DATA;
        }
        if (isAsyncIterable(value)) {
            return ObjectPlan.PUBLISHER;
        }
        return JsConversions.isCopiedUntyped(value) ? ObjectPlan.COPY : ObjectPlan.NONE;
    }

    static byte[] toBytes(Value array) {
        byte[] bytes = new byte[Math.toIntExact(array.getArraySize())];
        // an array of bytes over a buffer, as a Uint8Array is, is read from the buffer in one piece: an element at a
        // time is a call into the context for each byte
        if (bytes.length > 16 && array.hasMembers()) {
            Value width = array.getMember("BYTES_PER_ELEMENT");
            Value buffer = array.getMember("buffer");
            Value offset = array.getMember("byteOffset");
            if (width != null && width.fitsInInt() && width.asInt() == 1 && buffer != null && buffer.hasBufferElements() && offset != null && offset.fitsInLong()) {
                buffer.readBuffer(offset.asLong(), bytes, 0, bytes.length);
                return bytes;
            }
        }
        for (int i = 0; i < bytes.length; i++) {
            Value element = array.getArrayElement(i);
            if (!element.isNumber()) {
                throw new ClassCastException("An array that is given as bytes holds numbers: " + element + " at " + i);
            }
            bytes[i] = (byte) (element.fitsInInt() ? element.asInt() : (long) element.asDouble());
        }
        return bytes;
    }

    // The publisher of an object that for await can iterate, or null for any other value
    static @Nullable Publisher<?> publisher(Value value) {
        return isAsyncIterable(value) ? JsFunctions.iterated(Objects.requireNonNull(CURRENT.get()), value) : null;
    }

    // An object of JavaScript that for await can iterate, on the loop that is handing it to Java
    private static boolean isAsyncIterable(Value value) {
        JsEventLoop loop = CURRENT.get();
        return loop != null && !value.isHostObject() && value.hasMembers() && loop.asyncIterable.execute(value).asBoolean();
    }

    // The Java type of an annotation, which is a function to JavaScript that knows it. Null for any other value, and
    // for an annotation whose type the application does not have.
    private static @Nullable Class<?> annotationType(Value value) {
        if (value.isHostObject() || !value.canExecute() || !value.hasMember(JsModuleFileSystem.JAVA_TYPE_MEMBER)) {
            return null;
        }
        try {
            Value type = value.getMember(JsModuleFileSystem.JAVA_TYPE_MEMBER);
            return type != null && type.isHostObject() && type.asHostObject() instanceof Class<?> known ? known : null;
        } catch (PolyglotException e) {
            return null;
        }
    }

    // The Java type of a class of JavaScript, if it has one: that of the mapping an object of the class is known by
    private static @Nullable Class<?> javaType(List<JsClassMapping<?>> classes, Value type) {
        JsEventLoop loop = CURRENT.get();
        if (loop == null || type.isHostObject() || !type.canInstantiate() || !type.hasMember(PROTOTYPE)) {
            return null;
        }
        // an object of the class that no constructor ran for, which is all a mapping asks about
        JsClassMapping<?> mapping = classMapping(classes, loop.objectOf.execute(type.getMember(PROTOTYPE)));
        return mapping == null ? null : mapping.targetType();
    }

    // The mapping of the class an object is of, found once on each loop for each prototype. An object is of a class
    // where instanceof says so, which its prototype decides: a property named constructor says nothing, since
    // anything can be assigned to it.
    private static @Nullable JsClassMapping<?> classMapping(List<JsClassMapping<?>> classes, Value value) {
        JsEventLoop loop = CURRENT.get();
        if (loop == null) {
            return null;
        }
        Value known = loop.classMappings;
        if (known == null) {
            known = loop.context.eval("js", CLASS_MAPPINGS);
            loop.classMappings = known;
        }
        Value answer = known.execute(value);
        if (answer.isHostObject()) {
            return (JsClassMapping<?>) answer.asHostObject();
        }
        if (answer.isBoolean()) {
            return null;
        }
        // an object of a class is one of every class it extends: it is known by the most derived of them
        JsClassMapping<?> found = null;
        for (JsClassMapping<?> candidate : classes) {
            if ((found == null || found.targetType().isAssignableFrom(candidate.targetType())) && candidate.isInstance(value)) {
                found = candidate;
            }
        }
        known.executeVoid(value, found != null ? found : false);
        return found;
    }

    @SuppressWarnings("unchecked")
    private static <T> void register(HostAccess.Builder builder, TargetTypeMapping<T> mapping) {
        // Data is copied from whatever has the shape of its class. An object of a class that is not data is handed
        // to Java as itself, so only an object of that class will do.
        java.util.function.Predicate<Value> accepts = mapping instanceof JsClassMapping<T> known && JsBeanHolder.class.isAssignableFrom(mapping.targetType())
            ? value -> isObject(value) && known.isInstance(value)
            // the member of an enum is a string or a number, and the constant that went to JavaScript came as one
            : mapping instanceof JsEnumMapping<T> ? value -> value.isString() || value.isNumber()
            : JsEventLoop::isObject;
        builder.targetTypeMapping(Value.class, mapping.targetType(), accepts, mapping::convert);
        for (Class<?> assignable : mapping.assignableTargetTypes()) {
            builder.targetTypeMapping(Value.class, (Class<Object>) assignable, accepts, mapping::convert);
        }
    }

    // An object of JavaScript itself: not a Java object passing through, a function or an array. The TypeScript
    // compiler checked that it has the shape of the type it is handed to.
    static boolean isObject(Value value) {
        return value.hasMembers() && !value.isHostObject() && !value.isProxyObject() && !value.canExecute() && !value.hasArrayElements();
    }

    /**
     * Creates a context on the thread of an executor.
     *
     * @param engine The engine, shared by the event loops of an application so that they share compiled code
     * @param executor A scheduler that runs every task on one thread
     * @param modules The modules the context can import
     * @return The event loop
     */
    public static JsEventLoop create(Engine engine, ScheduledExecutorService executor, JsModuleFileSystem modules) {
        return create(engine, executor, modules, DEFAULT_HOST_ACCESS);
    }

    /**
     * Creates a context on the thread of an executor.
     *
     * @param engine The engine, shared by the event loops of an application so that they share compiled code
     * @param executor A scheduler that runs every task on one thread
     * @param modules The modules the context can import
     * @param hostAccess What JavaScript may reach of Java and how its values convert, from {@link #hostAccess}. The
     *     contexts of an engine have to be given the same instance: the engine refuses a context configured differently.
     * @return The event loop
     */
    public static JsEventLoop create(Engine engine, ScheduledExecutorService executor, JsModuleFileSystem modules, HostAccess hostAccess) {
        return await(start(engine, executor, modules, hostAccess, 0, VIRTUAL_THREADS));
    }

    // Starts the creation of a context on the thread of an executor, so that the loops of a group are created together
    static CompletableFuture<JsEventLoop> start(Engine engine, ScheduledExecutorService executor, JsModuleFileSystem modules, HostAccess hostAccess, int index, @Nullable Executor blockingExecutor) {
        Executor blocking = blockingExecutor != null ? blockingExecutor : VIRTUAL_THREADS;
        return CompletableFuture.supplyAsync(() -> new JsEventLoop(engine, executor, modules, hostAccess, index, blocking, null), executor);
    }

    /**
     * Creates a worker: a context that has no thread of its own, which the threads of an executor enter one at a
     * time. To be called by a thread that has entered the executor of the worker. That thread is in the worker when
     * this returns.
     *
     * @param engine The engine
     * @param executor What the worker runs on
     * @param modules The modules the context can import
     * @param hostAccess What JavaScript may reach of Java, as the event loops of the engine have it
     * @param index The number of the worker, which follows those of the event loops
     * @param blockingExecutor Runs the blocking calls of Java, or {@code null} to give each a virtual thread
     * @param name What the worker is called
     * @return The worker
     */
    static JsEventLoop worker(Engine engine, JsWorkerExecutor executor, JsModuleFileSystem modules, HostAccess hostAccess, int index, @Nullable Executor blockingExecutor, String name) {
        return new JsEventLoop(engine, executor, modules, hostAccess, index, blockingExecutor != null ? blockingExecutor : VIRTUAL_THREADS, name);
    }

    // Says which worker the calling thread is in, or that it has left the one it was in
    static void entered(@Nullable JsEventLoop worker) {
        if (worker == null) {
            CURRENT.remove();
        } else {
            CURRENT.set(worker);
        }
    }

    /**
     * @return What the threads of an executor enter this context through, or {@code null} for an event loop, which
     *     is one thread
     */
    @Nullable JsWorkerExecutor worker() {
        return executor instanceof JsWorkerExecutor entered ? entered : null;
    }

    // Whether an executor runs this loop
    boolean isRunBy(Executor other) {
        return executor == other;
    }

    // Stops what runs in the contexts and closes them, from a thread that is not in them
    void cancel() {
        ownedContexts.forEach(owned -> owned.close(true));
        context.close(true);
    }

    static JsEventLoop await(CompletableFuture<JsEventLoop> created) {
        try {
            return created.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while creating a JavaScript context", e);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause() != null ? e.getCause() : e;
            throw new IllegalStateException("Cannot create a JavaScript context: " + cause.getMessage(), cause);
        }
    }

    /**
     * @return The event loop the calling thread runs, or {@code null} when the thread is not an event loop
     */
    public static @Nullable JsEventLoop current() {
        return CURRENT.get();
    }

    /**
     * @return Whether the calling thread is the one that runs this loop's context: the thread of an event loop, or
     *     the thread that has entered a worker
     */
    public boolean inEventLoop() {
        return CURRENT.get() == this;
    }

    /**
     * @return The position of this loop in its group, or zero for a loop created on its own
     */
    public int index() {
        return index;
    }

    /**
     * @return The context. It is only to be used on the loop's thread.
     */
    public Context context() {
        return context;
    }

    /**
     * Runs a task on the loop's thread.
     *
     * @param task The task
     */
    public void execute(Runnable task) {
        // what is handed over runs with the propagated context of whoever hands it over, as the call would have if
        // it ran there: PropagatedContext.get() in a handler finds what a filter of the request added. A call on
        // the loop's thread hands over what runs later, when the thread has left the context of the call
        resume(JsPropagation.current(), task);
    }

    /**
     * Runs on the loop's thread what a call of JavaScript waits for: what settles a promise, or a callback. It runs
     * with the propagated context the call had when it began to wait, and not with that of the thread that hands the
     * task over, which is a thread of Java or the loop in the middle of another call. What continues after an
     * {@code await} runs inside the task, see {@link JsPropagation}.
     *
     * @param context The context of the call, or {@code null} where it had none
     * @param task The task
     */
    void resume(@Nullable PropagatedContext context, Runnable task) {
        Runnable carried = JsPropagation.carry(context, task);
        dispatch(() -> guarded(carried));
    }

    // Queues a task behind what the loop is doing, a wait included: the watch of blocked loops asks with it whether
    // the loop has come back
    void queue(Runnable task) {
        executor.execute(task);
    }

    // Hands a task to the loop's thread. A loop that waits for a call it carried to another loop runs the task as
    // it waits, whichever thread hands it over: the other loop may need it to answer, or a thread which that loop
    // waits for in turn, as it does in a blocking call of Java.
    private void dispatch(Runnable task) {
        if (waits > 0 && CURRENT.get() != this) {
            synchronized (waiting) {
                if (waits > 0) {
                    handedWhileWaiting.add(task);
                    waiting.notifyAll();
                    return;
                }
            }
        }
        executor.execute(task);
    }

    /**
     * Waits for what a call carried to another loop gives. An event loop that waits runs, as it waits, what other
     * threads hand it, so that two loops that need each other to answer do not wait for ever: an object of one loop
     * is read on its loop by the call the other loop carried there. Any other thread just waits.
     *
     * <p>The wait of an event loop ends when its thread is interrupted, with an {@link IllegalStateException}: the
     * call goes on where it was carried to.</p>
     *
     * @param future What the call gives
     * @param <T> The type of the value
     * @return The value
     */
    static <T> T waitFor(CompletableFuture<T> future) {
        JsEventLoop current = CURRENT.get();
        return current == null || future.isDone() ? future.join() : current.serving(future);
    }

    private <T> T serving(CompletableFuture<T> future) {
        synchronized (waiting) {
            waits++;
        }
        future.whenComplete((ignored, failure) -> {
            synchronized (waiting) {
                waiting.notifyAll();
            }
        });
        try {
            while (true) {
                Runnable next;
                synchronized (waiting) {
                    while (!future.isDone() && handedWhileWaiting.isEmpty()) {
                        waiting.wait();
                    }
                    // the loop goes on as soon as it has its answer: what it was handed since is left for later
                    next = future.isDone() ? null : handedWhileWaiting.poll();
                }
                if (next == null) {
                    break;
                }
                // no part of the call that waits: it runs without the context of that call, and with its own
                // where it carries one. What an element of the waiting call's context put into the thread, as the
                // diagnostic context of a logger, stays there: only what put it there can take it away
                if (PropagatedContext.exists()) {
                    PropagatedContext.empty().propagate(next);
                } else {
                    next.run();
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            if (!future.isDone()) {
                // to wait on without running what is handed over could wait for ever
                throw new IllegalStateException("Interrupted while waiting for a call that was carried to another event loop", e);
            }
        } finally {
            List<Runnable> left = new ArrayList<>();
            synchronized (waiting) {
                waits--;
                if (waits == 0) {
                    left.addAll(handedWhileWaiting);
                    handedWhileWaiting.clear();
                }
            }
            // what was handed over as the wait ended runs as any task does, unless the loop has closed meanwhile
            for (Runnable task : left) {
                try {
                    executor.execute(task);
                } catch (RejectedExecutionException e) {
                    refuse(task, String.valueOf(e.getMessage()));
                }
            }
        }
        return future.join();
    }

    /**
     * Tells whoever waits for a task that a loop took and did not run that it will not run: a computation whose
     * value is waited for fails with the reason. Any other task has nobody waiting.
     *
     * @param task The task
     * @param reason Why it does not run
     */
    static void refuse(Runnable task, String reason) {
        if (task instanceof Submitted<?> submitted) {
            submitted.refuse(reason);
        }
    }

    /**
     * Computes a value on the loop's thread.
     *
     * @param task The computation
     * @param <T> The type of the value
     * @return The value, completed on the loop's thread
     */
    public <T> CompletableFuture<T> submit(Supplier<T> task) {
        Submitted<T> submitted = new Submitted<>(PropagatedContext.wrapCurrent(task), new CompletableFuture<>());
        dispatch(submitted);
        return submitted.result();
    }

    /**
     * Gives a module that this context has evaluated what its methods and functions do now, see
     * {@link JsModulePatch}. To be called on the loop's thread.
     *
     * @param path The absolute path of the module
     * @param script The script that patches it, which is evaluated in the scope of the module
     * @return Whether the context had evaluated the module. One that has not reads it as it is now when it does.
     * @throws IllegalStateException If the modules of the context cannot be patched
     */
    boolean patchModule(String path, String script) {
        requireEventLoop();
        Value patcher = modulePatcher;
        if (patcher == null) {
            throw new IllegalStateException("The modules of this context do not hand over their scope, so they cannot be patched");
        }
        return patcher.execute(path, script).asBoolean();
    }

    /**
     * Imports a module. To be called on the loop's thread.
     *
     * @param path The absolute path of the module in the {@link JsModuleFileSystem}
     * @return The namespace of the module: its exports as members
     */
    public Value importModule(String path) {
        requireEventLoop();
        return context.eval(modules.importSource(path)).getMember("default");
    }

    /**
     * @return The value {@code undefined} of JavaScript
     */
    Value undefined() {
        return undefined;
    }

    /**
     * @return A new, empty array of JavaScript. To be called on the loop's thread.
     */
    public Value newArray() {
        return arrayFactory.execute();
    }

    /**
     * @return A new object of JavaScript without properties. To be called on the loop's thread.
     */
    public Value newObject() {
        return objectFactory.execute();
    }

    /**
     * @return A new, empty {@code Map} of JavaScript. To be called on the loop's thread.
     */
    public Value newMap() {
        return mapFactory.execute();
    }

    /**
     * @param number A number
     * @return The {@code bigint} of JavaScript. To be called on the loop's thread.
     */
    Value newBigInt(BigInteger number) {
        return bigIntFactory.execute(number.toString());
    }

    /**
     * @return A new, empty {@code Set} of JavaScript. To be called on the loop's thread.
     */
    public Value newSet() {
        return setFactory.execute();
    }

    /**
     * Finds a class a module exports. To be called on the loop's thread.
     *
     * @param path The absolute path of the module
     * @param name The name the class is exported with
     * @return The class, which is looked up once for the loop
     */
    public Value exported(String path, String name) {
        requireEventLoop();
        return exported.computeIfAbsent(path + "#" + name, ignored -> {
            Value type = importModule(path).getMember(name);
            if (type == null || !type.canInstantiate()) {
                throw new IllegalStateException("The module [" + path + "] exports no class named [" + name + "]");
            }
            return type;
        });
    }

    /**
     * The function of a data class that makes its Java copy, on this loop. To be called on the loop's thread.
     *
     * @param copy How a data class is copied to Java by JavaScript
     * @return Its function on this loop, evaluated once
     */
    Value dataCopy(JsDataCopy copy) {
        requireEventLoop();
        Value function = dataCopies.get(copy);
        if (function == null) {
            function = copy.evaluate(this);
            dataCopies.put(copy, function);
        }
        return function;
    }

    /**
     * Evaluates a function of JavaScript on this loop. To be called on the loop's thread.
     *
     * @param source A function of JavaScript
     * @return It evaluated on this loop
     */
    Value eval(String source) {
        return context.eval("js", source);
    }

    /**
     * @param value A value of this loop. To be called on the loop's thread.
     * @param path The absolute path of a module
     * @param name The name a class is exported with
     * @return Whether the value is an object of that class, or of a class that extends it
     */
    public boolean isInstance(Value value, String path, String name) {
        return instanceOf.execute(value, exported(path, name)).asBoolean();
    }

    /**
     * Exposes a Java result that arrives later to JavaScript, where it can be awaited.
     *
     * @param stage The stage. It may complete on any thread.
     * @return A promise that settles on the loop's thread when the stage completes
     */
    public Value toPromise(CompletionStage<?> stage) {
        requireEventLoop();
        PropagatedContext carried = JsPropagation.current();
        return promiseFactory.execute((ProxyExecutable) arguments -> {
            Value resolve = arguments[0];
            Value reject = arguments[1];
            stage.whenComplete((value, failure) -> resume(carried, () -> {
                if (failure == null) {
                    settle(resolve, reject, value);
                } else {
                    // The Java exception itself, as a call that fails without a stage in between throws it
                    reject.executeVoid(JsConversions.toJs(this, unwrap(failure)));
                }
            }));
            return null;
        });
    }

    // Settles a promise with what Java gave. What cannot be handed to this loop, such as an object of a class of
    // TypeScript that another loop created, rejects the promise: left to throw, it would leave whoever awaits it
    // waiting for ever.
    void settle(Value resolve, Value reject, @Nullable Object value) {
        Object given;
        try {
            given = JsConversions.dataToJs(this, value);
        } catch (RuntimeException e) {
            reject.executeVoid(JsConversions.toJs(this, e));
            return;
        }
        resolve.executeVoid(given);
    }

    /**
     * Exposes the first item of a publisher to JavaScript, where it can be awaited. One item is requested and the
     * subscription is cancelled when it arrives. A publisher that completes without an item gives {@code null}.
     *
     * @param publisher The publisher. It may signal on any thread.
     * @return A promise that settles on the loop's thread
     */
    public Value toPromise(Publisher<?> publisher) {
        requireEventLoop();
        PropagatedContext carried = JsPropagation.current();
        return promiseFactory.execute((ProxyExecutable) arguments -> {
            publisher.subscribe(new JsFirstItemSubscriber(this, carried, arguments[0], arguments[1]));
            return null;
        });
    }

    /**
     * Calls Java off the loop and exposes what it returns to JavaScript, where it can be awaited.
     *
     * @param call The call. It runs on a thread that may block, a virtual thread unless the group was given another
     *     executor, and so it must not touch a JavaScript object.
     * @return A promise that settles on the loop's thread
     */
    public Value blocking(Callable<?> call) {
        requireEventLoop();
        // the call of Java runs with the propagated context of the call that makes it, as what follows it does
        PropagatedContext carried = JsPropagation.current();
        Callable<?> carriedCall = JsPropagation.carry(carried, call);
        return promiseFactory.execute((ProxyExecutable) arguments -> {
            Value resolve = arguments[0];
            Value reject = arguments[1];
            blockingExecutor.execute(() -> {
                Object result;
                try {
                    result = carriedCall.call();
                } catch (Throwable e) {
                    Throwable failure = unwrap(e);
                    resume(carried, () -> reject.executeVoid(JsConversions.toJs(this, failure)));
                    return;
                }
                resume(carried, () -> resolve.executeVoid(JsConversions.dataToJs(this, result)));
            });
            return null;
        });
    }

    /**
     * Gives JavaScript a view of a Java object whose blocking methods return promises and run off the loop.
     *
     * @param methods The Java object and its blocking methods
     * @return The view, for this loop
     */
    public Object blockingView(JsBlockingMethods methods) {
        return new JsBlockingView(this, methods);
    }

    /**
     * Exposes what a JavaScript call returned as a publisher. To be called on the loop's thread.
     *
     * @param result An async iterable, such as what an async generator returns, whose items are published as they are
     *     requested; a promise or a plain value, published as the only item, or as none when it is {@code null}; or a
     *     Java publisher handed back untouched
     * @param converter Converts each item to Java, on the loop's thread
     * @param <T> The Java type of an item
     * @return The publisher. It signals on the loop's thread.
     */
    public <T> Publisher<T> toPublisher(Value result, PolyglotValueConverter<T> converter) {
        requireEventLoop();
        if (result.isHostObject() && isPublisher(result)) {
            return Publishers.convertToPublisher(ConversionService.SHARED, result.asHostObject());
        }
        Value iterator = asyncIterator.execute(result);
        return subscriber -> execute(() -> new JsSubscription<>(this, result, iterator.isNull() ? null : iterator, converter, subscriber).start());
    }

    /**
     * Follows what a JavaScript call returned to its eventual value. To be called on the loop's thread.
     *
     * @param result A promise, another thenable, or a plain value
     * @param converter Converts the settled value to Java. It runs on the loop's thread, the only place the value can
     *     be read.
     * @param <T> The Java type
     * @return The converted value, completed on the loop's thread
     */
    public <T> CompletableFuture<T> toCompletableFuture(Value result, PolyglotValueConverter<T> converter) {
        requireEventLoop();
        CompletableFuture<T> future = new CompletableFuture<>();
        // what Java does with the value runs with the propagated context of the call, whichever call settled it
        PropagatedContext carried = JsPropagation.current();
        if (result.isHostObject() && result.asHostObject() instanceof CompletionStage<?> stage) {
            // JavaScript handed back a Java stage untouched
            stage.whenComplete((value, failure) -> resume(carried, () -> {
                if (failure == null) {
                    complete(future, context.asValue(value), converter);
                } else {
                    future.completeExceptionally(unwrap(failure));
                }
            }));
        } else if (result.canInvokeMember("then")) {
            result.invokeMember("then",
                (ProxyExecutable) arguments -> {
                    Value value = arguments.length > 0 ? arguments[0] : context.asValue(null);
                    // not inside this promise job: what waits for the future may call JavaScript again
                    resume(carried, () -> complete(future, value, converter));
                    return null;
                },
                (ProxyExecutable) arguments -> {
                    Throwable failure = rejection(arguments.length > 0 ? arguments[0] : null);
                    resume(carried, () -> future.completeExceptionally(failure));
                    return null;
                });
        } else {
            complete(future, result, converter);
        }
        return future;
    }

    /**
     * @param handler Receives what a timer or an immediate callback threw. Nothing awaits those, so there is nowhere
     *     else for the failure to go.
     */
    public void onUncaughtError(Consumer<Throwable> handler) {
        this.uncaughtErrorHandler = handler;
    }

    /**
     * Reports a failure that nothing awaits, to the handler of uncaught errors.
     *
     * @param error The failure
     */
    void uncaught(Throwable error) {
        uncaughtErrorHandler.accept(error instanceof CompletionException && error.getCause() != null ? error.getCause() : error);
    }

    /**
     * Cancels the timers and closes the context, on the loop's thread.
     */
    @Override
    public void close() {
        Runnable close = () -> {
            timers.values().forEach(timer -> timer.cancel(false));
            timers.clear();
            CURRENT.remove();
            ownedContexts.forEach(owned -> owned.close(true));
            ownedContexts.clear();
            context.close();
        };
        if (inEventLoop()) {
            close.run();
        } else {
            CompletableFuture.runAsync(close, executor).join();
        }
    }

    // What a rejected promise failed with
    static Throwable rejection(@Nullable Value reason) {
        return JsExceptions.rejection(reason);
    }

    static Throwable unwrap(Throwable failure) {
        Throwable current = failure;
        while ((current instanceof CompletionException || current instanceof ExecutionException || current instanceof java.lang.reflect.InvocationTargetException) && current.getCause() != null) {
            current = current.getCause();
        }
        return current;
    }

    static boolean isPublisher(Value value) {
        return value.isHostObject() && value.asHostObject() != null && PUBLISHER.get(value.asHostObject().getClass());
    }

    private static boolean isAwaitable(Value value) {
        if (!value.isHostObject()) {
            return false;
        }
        Object host = value.asHostObject();
        return host instanceof CompletionStage<?> || host instanceof JsSinglePublisher<?> || (host != null && SINGLE_PUBLISHER.get(host.getClass()));
    }

    private static Publisher<Object> publisherOf(Value value) {
        return Publishers.convertToPublisher(ConversionService.SHARED, value.asHostObject());
    }

    private Value awaitableToPromise(Value value) {
        Object host = value.asHostObject();
        return host instanceof CompletionStage<?> stage ? toPromise(stage) : toPromise(publisherOf(value));
    }

    private static <T> void complete(CompletableFuture<T> future, Value value, PolyglotValueConverter<T> converter) {
        try {
            future.complete(converter.convert(value));
        } catch (Exception e) {
            future.completeExceptionally(e);
        }
    }

    private Object startTimer(Value[] arguments, boolean repeat) {
        Value callback = arguments[0];
        // A delay under a millisecond runs after one, as in Node.js
        long delay = arguments.length > 1 && arguments[1].isNumber() ? Math.max(1, (long) arguments[1].asDouble()) : 1;
        Object[] callbackArguments = arguments.length > 2 ? Arrays.copyOfRange(arguments, 2, arguments.length) : NO_ARGUMENTS;
        int id = ++lastTimer;
        // the callback runs with the propagated context of the call that started the timer
        Runnable run = JsPropagation.carry(JsPropagation.current(), () -> {
            if (!repeat) {
                timers.remove(id);
            }
            callback.executeVoid(callbackArguments);
        });
        Runnable task = () -> guarded(run);
        timers.put(id, repeat
            ? executor.scheduleAtFixedRate(task, delay, delay, TimeUnit.MILLISECONDS)
            : executor.schedule(task, delay, TimeUnit.MILLISECONDS));
        return id;
    }

    private @Nullable Object clearTimer(Value[] arguments) {
        if (arguments.length > 0 && arguments[0].fitsInInt()) {
            ScheduledFuture<?> timer = timers.remove(arguments[0].asInt());
            if (timer != null) {
                timer.cancel(false);
            }
        }
        return null;
    }

    private @Nullable Object setImmediate(Value[] arguments) {
        Value callback = arguments[0];
        Object[] callbackArguments = arguments.length > 1 ? Arrays.copyOfRange(arguments, 1, arguments.length) : NO_ARGUMENTS;
        execute(() -> callback.executeVoid(callbackArguments));
        return null;
    }

    void guarded(Runnable task) {
        try {
            task.run();
        } catch (Exception e) {
            // A scheduled task that throws is never run again, and nothing else would report the failure
            uncaughtErrorHandler.accept(e);
        }
    }

    // Micronaut is about to create the object of a bean whose class extends a Java class: its Java object exists
    void creating(@Nullable Value type) {
        this.creating = type;
    }

    // The group tells its loops how the classes that extend a Java class are given a Java object
    void javaBases(List<JsJavaBaseMapping<?>> mappings) {
        this.javaBases = mappings;
    }

    // The group tells its loops which classes extend a class that was compiled before them
    void laterSubclasses(Map<Class<?>, List<JsClassMapping<?>>> subclasses) {
        this.laterSubclasses = subclasses;
    }

    /**
     * Converts an object of a class that extends a class compiled before it, which the Java type of that class does
     * not know of. To be called on the loop's thread.
     *
     * @param value An object of this loop
     * @param type The Java type of a class
     * @return The Java type of the class that extends it and that the object is of, or null if it is of none
     */
    @Nullable Object laterSubclass(Value value, Class<?> type) {
        List<JsClassMapping<?>> subclasses = laterSubclasses.get(type);
        if (subclasses != null) {
            for (JsClassMapping<?> subclass : subclasses) {
                if (subclass.isInstance(value)) {
                    return subclass.convert(value);
                }
            }
        }
        return null;
    }

    // Called as the constructor of a class that extends a Java class calls super()
    private void adopt(Value object, Value newTarget, Value arguments) {
        Value byMicronaut = creating;
        if (byMicronaut != null && byMicronaut.equals(newTarget)) {
            // the object of a bean, which has its Java object already
            creating = null;
            return;
        }
        JsJavaBaseMapping<?> mapping = adopters.computeIfAbsent(newTarget, type -> {
            for (JsJavaBaseMapping<?> candidate : javaBases) {
                if (candidate.isClass(type)) {
                    return Optional.of(candidate);
                }
            }
            return Optional.empty();
        }).orElse(null);
        if (mapping == null) {
            Value name = newTarget.getMember("name");
            throw new IllegalStateException("The class [" + (name == null ? "?" : name.asString()) + "] extends a Java class and is created with new, "
                + "but the build wrote no Java type to create for it: the class has to be exported by its module");
        }
        mapping.adopt(object, arguments);
    }

    /**
     * Gives the JavaScript object that stands for a Java object that is data. An object that is shared, of a class
     * the configuration is bound to, has one copy on the loop. Any other is copied each time. To be called on the
     * loop's thread.
     *
     * @param data The Java object
     * @return The JavaScript object, which belongs to the loop
     */
    Value dataObject(JsDataObject data) {
        if (!(data instanceof JsSharedData)) {
            return data.asPolyglotValue(this);
        }
        requireEventLoop();
        Value copy = sharedData.get(data);
        if (copy == null) {
            copy = data.asPolyglotValue(this);
            sharedData.put(data, copy);
            Set<Object> copied = sharedByGroup;
            if (copied != null) {
                copied.add(data);
            }
        }
        return copy;
    }

    /**
     * Brings the copy the loop has of a shared object up to date, if it has one: the object the classes of the loop
     * hold stays the same object, and is assigned what the Java object holds now. To be called on the loop's thread.
     *
     * @param data The Java object, which Micronaut has injected again
     */
    void refresh(JsSharedData data) {
        requireEventLoop();
        Value copy = sharedData.get(data);
        if (copy != null) {
            Value now = data.asPolyglotValue(this);
            for (String member : now.getMemberKeys()) {
                copy.putMember(member, now.getMember(member));
            }
        }
    }

    // Drops the copy the loop has of a shared object that Micronaut has destroyed. To be called on the loop's thread.
    void forget(JsSharedData data) {
        sharedData.remove(data);
    }

    /**
     * Gives an object that follows another: each time it is used, it is the object the supplier gives then. It is
     * what a class is handed for a bean that a proxy stands in front of. To be called on the loop's thread.
     *
     * @param current Gives the object that is meant at the moment, on the loop's thread
     * @param advised Gives what calls a method through the proxy, for the name of a method the proxy advises,
     *     and {@code null} for any other name
     * @return The object
     */
    Value following(Supplier<Value> current, java.util.function.Function<String, @Nullable ProxyExecutable> advised) {
        requireEventLoop();
        Value factory = following;
        if (factory == null) {
            factory = context.eval("js", FOLLOWING);
            following = factory;
        }
        return factory.execute((ProxyExecutable) ignored -> current.get(), (ProxyExecutable) name -> advised.apply(name[0].asString()));
    }

    /**
     * @param instance An object of this loop. To be called on the loop's thread.
     * @param name The name of a method
     * @return Whether the object has the method from its class, and not as a property of its own
     */
    boolean inherits(Value instance, String name) {
        return inheritance().getMember("has").execute(instance, name).asBoolean();
    }

    /**
     * Calls the method an object has from its class, whatever the object itself holds under the name. To be called
     * on the loop's thread.
     *
     * @param instance An object of this loop
     * @param name The name of the method
     * @param arguments The arguments
     * @return What the method returned
     */
    Value inherited(Value instance, String name, Object[] arguments) {
        Object[] given = new Object[arguments.length + 2];
        given[0] = instance;
        given[1] = name;
        System.arraycopy(arguments, 0, given, 2, arguments.length);
        return inheritance().getMember("call").execute(given);
    }

    private Value inheritance() {
        requireEventLoop();
        Value known = inheritance;
        if (known == null) {
            known = context.eval("js", INHERITANCE);
            inheritance = known;
        }
        return known;
    }

    // The object this loop has for a Java object that a Java method handed to TypeScript as it is: the object of a
    // bean, or a copy of data, which is made once for each Java object so that what is read twice is the same
    private @Nullable Object standsFor(Object java) {
        try {
            if (java instanceof JsBeanHolder holder) {
                return holder.micronautJsBean().instance(this);
            }
            return standIns.computeIfAbsent(java, copied -> JsConversions.toJs(this, copied));
        } catch (RuntimeException e) {
            // an object of another loop, for example: it has no member this loop can read
            return null;
        }
    }

    // A field of the one object of a bean that lives on another loop, read there; undefined for anything else
    private @Nullable Object readElsewhere(Object java, String member) {
        if (java instanceof JsBeanHolder holder && holder.micronautJsBean().elsewhere(this)) {
            Object read = holder.micronautJsBean().readElsewhere(member);
            return read == null ? null : JsConversions.toJs(this, read);
        }
        return null;
    }

    // The group tells its loops where it keeps which shared objects any of them has copied
    void shareWith(Set<Object> copiedByGroup) {
        this.sharedByGroup = copiedByGroup;
    }

    // and which group they are of
    void join(JsEventLoopGroup joined) {
        this.group = joined;
    }

    /**
     * @return The group the loop is one of, or null for a loop that was created on its own
     */
    @Nullable JsEventLoopGroup group() {
        return group;
    }

    /**
     * A context that runs no JavaScript, which any thread may therefore enter. The object Java is handed for a
     * function is made in it, so that a call of that object reaches Java code first, on whichever thread makes it,
     * and is carried to this loop from there. To be called on the loop's thread.
     *
     * @return The context
     */
    Context bridge() {
        requireEventLoop();
        Context created = bridge;
        if (created == null) {
            created = Context.newBuilder().engine(engine).allowHostAccess(hostAccess).build();
            ownedContexts.add(created);
            bridge = created;
        }
        return created;
    }

    /**
     * Notes the Java object that stands for a JavaScript object: the bean whose object on this loop it is, or what
     * Java was handed in its place. The object carries it from then on, so that it is the same Java object each
     * time the object reaches Java. To be called on the loop's thread.
     *
     * @param object The JavaScript object
     * @param java The Java object
     */
    void remember(Value object, Object java) {
        requireEventLoop();
        javaObjects().getMember("set").executeVoid(object, java);
    }

    /**
     * @param object A JavaScript object of this loop. To be called on the loop's thread.
     * @return The Java object that stands for it, or null if it has none yet
     */
    @Nullable Object javaObjectOf(Value object) {
        requireEventLoop();
        Value java = javaObjects().getMember("get").execute(object);
        return java.isHostObject() ? java.asHostObject() : null;
    }

    private Value javaObjects() {
        Value known = javaObjects;
        if (known == null) {
            known = context.eval("js", JAVA_OBJECTS);
            javaObjects = known;
        }
        return known;
    }

    /**
     * Ties the JavaScript object of a class that extends a Java class to the Java object that is of that class. The
     * JavaScript object is given the Java object under a symbol. The prototype that stands for the Java class is
     * given a method for each method of the Java class, which calls that method on the Java object: it is what a
     * method the class inherits is, and what {@code super.method()} reaches from one it overrides. To be called on
     * the loop's thread.
     *
     * @param instance The JavaScript object
     * @param java The Java object, of the type the build wrote for the class
     * @param methods The names of the methods of the Java class
     */
    void extend(Value instance, Object java, String[] methods) {
        requireEventLoop();
        Value tie = javaTie;
        if (tie == null) {
            tie = context.eval("js", JAVA_TIE);
            javaTie = tie;
        }
        // what the Java method returns comes back as TypeScript declares it: data as an object of its class
        ProxyExecutable converted = returned -> returned[0].isHostObject() ? JsConversions.dataToJs(this, returned[0].asHostObject()) : returned[0];
        tie.executeVoid(instance, java, ProxyArray.fromArray((Object[]) methods), JsBean.SUPER_PREFIX, converted);
    }

    private void requireEventLoop() {
        if (!inEventLoop()) {
            throw new IllegalStateException("A JavaScript context is only used on " + name + ", not on [" + Thread.currentThread().getName() + "]");
        }
    }

    /**
     * A computation that was handed to a loop, with what waits for its value. A loop that closes before it came to
     * the computation refuses it, so that nobody waits for a value that never comes.
     *
     * @param task The computation
     * @param result Its value
     * @param <T> The type of the value
     */
    record Submitted<T>(Supplier<T> task, CompletableFuture<T> result) implements Runnable {

        @Override
        public void run() {
            try {
                result.complete(task.get());
            } catch (Throwable e) {
                result.completeExceptionally(e);
            }
        }

        void refuse(String reason) {
            result.completeExceptionally(new RejectedExecutionException(reason));
        }
    }
}

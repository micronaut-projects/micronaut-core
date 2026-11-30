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
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.annotation.UsedByGeneratedCode;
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
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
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
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * One JavaScript context and the single thread that runs it.
 *
 * <p>GraalJS refuses a context to two threads at once, so a context belongs to one event loop for its whole life:
 * the executor given to {@link #create} must run every task on the same thread, as a Netty {@code EventLoop} does.
 * The engine supplies promises and drains their jobs whenever a call from Java returns. Everything else an event
 * loop offers is installed here on top of the executor: timers, {@code setImmediate} and {@code queueMicrotask}, the
 * web APIs that the scripts of {@link JsScript} define, and
 * the conversion between promises and {@link CompletionStage}s, which hops back to the loop when a stage completes
 * on another thread.</p>
 *
 * <p>A worker context is the exception to the single thread. It is everything an event loop is, on the threads of an
 * executor: one of them is in it at a time, for a call that may block, and the next call may be made by another. What
 * says which thread runs a context is therefore not the thread it was created on but the one that has entered it,
 * which for an event loop is the same thread for its whole life.</p>
 *
 * @since 5.4.0
 */
@Experimental
@UsedByGeneratedCode
public final class JsEventLoop implements AutoCloseable {

    // the prefix of the member an @EveryLoop method is kept as, which the run time calls on every loop
    static final String EVERY_LOOP_PREFIX = "__micronautEveryLoop$";
    static final int ISOLATED = -1;

    // The loop a thread runs, for the life of the thread, or the worker it is in. It is no scoped value: a scoped
    // value is bound for the calls beneath a frame, and a thread of the server calls a bean with no frame of the run
    // time beneath the call. What the bean asks is which loop its own thread is, and only the thread can say.
    private static final ThreadLocal<@Nullable JsEventLoop> CURRENT = new ThreadLocal<>();
    private static final Logger LOG = LoggerFactory.getLogger(JsEventLoop.class);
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
    // what the build calls with the prototype of a class and the methods it marks @EveryLoop, and the prefix of the
    // member each such method is kept as, which the run time calls on every loop
    private static final String EVERY_LOOP_FUNCTION = "__micronautEveryLoop";
    private static final String PROTOTYPE = "prototype";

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
    // What the loop has begun and not finished: the calls of Java that wait for what JavaScript returned to settle,
    // and what JavaScript awaits of Java. Written on the loop's thread alone, and read by whoever reports it.
    private final AtomicInteger unfinished = new AtomicInteger();
    // who waits for the loop to have nothing unfinished, told on the loop's thread
    private final List<Runnable> idleWaiters = new ArrayList<>();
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
    private final @Nullable Runnable onClose;
    private final AtomicBoolean closed = new AtomicBoolean();
    // Bean instances owned by an isolated context (e.g. a Vitest file run), released when the isolated loop closes
    private final @Nullable IdentityHashMap<JsBean, Value> isolatedBeans;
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
    private final JsStandIns standIns = new JsStandIns();
    // answers the mapping of the class an object was handed to Java as, evaluated when first needed
    private @Nullable Value classMappings;
    private final JsTimers timers;
    // what is told of a failure nothing awaits, until the application says what is
    private volatile Consumer<Throwable> uncaughtErrorHandler = error -> LOG.error("A timer, an immediate callback or another task of JavaScript failed, and nothing awaited it", error);
    // evaluates a script in the scope of a module of this context, where the modules can be patched
    private @Nullable Value modulePatcher;

    private JsEventLoop(Engine engine, ScheduledExecutorService executor, JsModuleFileSystem modules, HostAccess hostAccess, int index, Executor blockingExecutor, @Nullable String name, @Nullable Runnable onClose) {
        this.executor = executor;
        this.modules = modules;
        this.index = index;
        this.blockingExecutor = blockingExecutor;
        this.onClose = onClose;
        this.isolatedBeans = index == ISOLATED ? new IdentityHashMap<>() : null;
        this.name = name != null ? name : "its event loop thread [" + Thread.currentThread().getName() + "]";
        this.engine = engine;
        this.hostAccess = hostAccess;
        this.timers = new JsTimers(this, executor);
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
        try {
            // one script for all of them, which every context of the engine shares
            Value values = context.eval(JsScript.VALUES.source());
            this.promiseFactory = values.getMember("promise");
            this.asyncIterator = values.getMember("asyncIterator");
            this.asyncIterable = values.getMember("asyncIterable");
            this.objectOf = values.getMember("objectOf");
            this.instanceOf = values.getMember("instanceOf");
            this.arrayFactory = values.getMember("array");
            this.undefined = values.getMember("undefined").execute();
            this.objectFactory = values.getMember("object");
            this.mapFactory = values.getMember("map");
            this.bigIntFactory = values.getMember("bigInt");
            this.setFactory = values.getMember("set");
            interoperate();
            CURRENT.set(this);
            installPlatform(context);
        } catch (RuntimeException | Error e) {
            // a loop that could not be created holds no context, and is not the loop of the thread
            if (CURRENT.get() == this) {
                CURRENT.remove();
            }
            context.close(true);
            throw e;
        }
    }

    // What makes a stage awaitable and a publisher iterable, and reads what a Java object stands for
    private void interoperate() {
        Value installed = context.eval(JsScript.JAVA_INTEROP.source()).execute(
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
            throw new IllegalStateException("GraalJS gives a Java object no prototype of its own: the option js.foreign-object-prototype must not be disabled");
        }
    }

    // What an event loop offers a context beyond the language: its timers, and the web APIs the engine leaves to
    // whoever embeds it. A timer runs its callback on the loop's thread, in the context the callback belongs to.
    private void installPlatform(Context target) {
        Value global = target.getBindings("js");
        timers.install(global);
        target.eval("js", "globalThis.queueMicrotask = (callback) => { Promise.resolve().then(callback); };");
        if (modules.isPatchable() && target.equals(context)) {
            modulePatcher = target.eval(JsScript.MODULE_PATCHES.source());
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
        // handler given to catch is one, since catch calls then; an await is not, since a block catches what it throws
        target.eval(JsScript.REJECTION_HANDLERS.source()).executeVoid(global.getMember(CAUGHT_FUNCTION));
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
        // to the Java object of the bean, which calls the method on every loop, as a call from Java does
        global.putMember(EVERY_LOOP_FUNCTION, target.eval(JsScript.EVERY_LOOP.source()).execute((ProxyExecutable) arguments -> {
            Object java = target.equals(context) && isObject(arguments[0]) ? javaObjectOf(arguments[0]) : null;
            return java instanceof JsBeanHolder ? java : null;
        }, (ProxyExecutable) arguments -> {
            JsEventLoopGroup loops = target.equals(context) ? group() : null;
            if (loops == null) {
                return false;
            }
            // the class of this loop's application, which need not be the one that last started
            JsBean statics = loops.statics(arguments[0].asString(), arguments[1].asString());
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
        target.eval(JsScript.WEB_APIS.source()).executeVoid(
            (ProxyExecutable) arguments -> (System.nanoTime() - created) / 1_000_000d,
            (ProxyExecutable) arguments -> toJsBytes(arguments[0].asString().getBytes(StandardCharsets.UTF_8)),
            (ProxyExecutable) arguments -> decodeUtf8(arguments[0], arguments.length > 1 && arguments[1].asBoolean()),
            (ProxyExecutable) arguments -> arguments[0].isHostObject() || arguments[0].isProxyObject(),
            (ProxyExecutable) arguments -> {
                byte[] bytes = new byte[arguments[0].asInt()];
                random.nextBytes(bytes);
                return toJsBytes(bytes);
            });
        target.eval(JsScript.URL.source()).executeVoid(
            (ProxyExecutable) arguments -> java.net.IDN.toASCII(arguments[0].asString(), java.net.IDN.ALLOW_UNASSIGNED));
        target.eval(JsScript.FETCH.source()).executeVoid(
            (ProxyExecutable) arguments -> httpClient() != null,
            (ProxyExecutable) this::fetch,
            (ProxyExecutable) arguments -> toJsBytes(arguments[0].asString().getBytes(StandardCharsets.UTF_8)),
            (ProxyExecutable) arguments -> decodeUtf8(arguments[0], false));
        target.eval(JsScript.STREAMS.source()).executeVoid();
        target.eval(JsScript.CRYPTO.source()).executeVoid((ProxyExecutable) JsCrypto::call,
            (ProxyExecutable) arguments -> toJsBytes(arguments[0].asHostObject()));
        target.eval(JsScript.PROCESS.source()).executeVoid(
            (ProxyExecutable) arguments -> modules.access().environment(),
            JsProcess.platform(), JsProcess.arch(), ProcessHandle.current().pid(), System.getProperty("user.dir", "/"),
            (ProxyExecutable) arguments -> {
                uncaught(rejection(arguments.length == 0 ? null : arguments[0]));
                return null;
            });
        if (JsConsole.isAvailable()) {
            // the context of the application imports the module; another context of the loop has no modules, and runs its text
            JsConsole.install(target.eval(JsScript.CONSOLE.source()),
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
        // what the response settles continues with the propagated context of the call that fetches, which the client
        // carries to what it tells the listener
        return client.send(this, arguments[0].asString(), arguments[1].asString(), headers, arguments[3].isNull() ? null : toBytes(arguments[3]), arguments[4]);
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
        // One mapping decides, in that order: the engine checks every mapping that targets Object for each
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
        // engine would hand over a view, good on this thread only, which a Set and a Map are not even that.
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

    /**
     * The bytes of Java as a script is given them: a buffer over the array, which GraalJS takes as the store of an
     * ArrayBuffer, so that the script copies them into a buffer of its own in one piece. An array of Java is an array
     * to JavaScript, which reads it an element, and a call out of the context, at a time.
     *
     * @param bytes The bytes, which the script may change
     * @return The buffer over them
     */
    static ByteBuffer toJsBytes(byte[] bytes) {
        return ByteBuffer.wrap(bytes);
    }

    // The text of bytes in UTF-8: what is no UTF-8 is a replacement character, or, where the decoding is fatal, null
    private static @Nullable String decodeUtf8(Value given, boolean fatal) {
        byte[] bytes = given.isHostObject() && given.asHostObject() instanceof byte[] java ? java : toBytes(given);
        if (!fatal) {
            return new String(bytes, StandardCharsets.UTF_8);
        }
        try {
            return StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
                .toString();
        } catch (CharacterCodingException e) {
            return null;
        }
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
            known = loop.context.eval(JsScript.CLASS_MAPPINGS.source());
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
        return start(engine, executor, modules, hostAccess, index, blockingExecutor, null, null);
    }

    static CompletableFuture<JsEventLoop> start(Engine engine, ScheduledExecutorService executor, JsModuleFileSystem modules, HostAccess hostAccess, int index, @Nullable Executor blockingExecutor, @Nullable String name, @Nullable Runnable onClose) {
        Executor blocking = blockingExecutor != null ? blockingExecutor : VIRTUAL_THREADS;
        return CompletableFuture.supplyAsync(() -> new JsEventLoop(engine, executor, modules, hostAccess, index, blocking, name, onClose), executor);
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
        return new JsEventLoop(engine, executor, modules, hostAccess, index, blockingExecutor != null ? blockingExecutor : VIRTUAL_THREADS, name, null);
    }

    boolean isIsolated() {
        return index == ISOLATED;
    }

    @Nullable Value isolatedBean(JsBean bean) {
        return isolatedBeans == null ? null : isolatedBeans.get(bean);
    }

    void holdIsolatedBean(JsBean bean, @Nullable Value object) {
        if (isolatedBeans == null) {
            return;
        }
        if (object == null) {
            isolatedBeans.remove(bean);
        } else {
            isolatedBeans.put(bean, object);
        }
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

    /**
     * Stops what runs in the contexts and closes them, from a thread that is not in them.
     */
    @Internal
    public void cancel() {
        try {
            ownedContexts.forEach(owned -> owned.close(true));
            context.close(true);
        } finally {
            finishClose();
        }
    }

    private void finishClose() {
        if (closed.compareAndSet(false, true) && onClose != null) {
            onClose.run();
        }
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
    // waits for in turn, as it does in a blocking call of Java. The task so runs before those queued before the wait
    // began: the tasks of one source that are to run in order go through JsOrderedTasks.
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
     * @param source A function of JavaScript, as one source that every loop evaluates
     * @return It evaluated on this loop
     */
    Value eval(org.graalvm.polyglot.Source source) {
        return context.eval(source);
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
            stage.whenComplete((value, failure) -> resumeUnlessClosed(carried, () -> finishing(() -> {
                if (failure == null) {
                    settle(resolve, reject, value);
                } else {
                    // The Java exception itself, as a call that fails without a stage in between throws it
                    reject.executeVoid(JsConversions.toJs(this, unwrap(failure)));
                }
            })));
            // once the stage has taken the callback, which runs in a task after this one: a stage that throws
            // instead rejects the promise, and leaves nothing unfinished
            began();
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
            new JsFirstItemSubscriber(this, carried, arguments[0], arguments[1]).subscribeTo(publisher);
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
        return promiseFactory.execute((ProxyExecutable) arguments -> {
            Value resolve = arguments[0];
            Value reject = arguments[1];
            blocking(call, (result, failure) -> {
                if (failure == null) {
                    settle(resolve, reject, result);
                } else {
                    reject.executeVoid(JsConversions.toJs(this, failure));
                }
            });
            return null;
        });
    }

    /**
     * Calls Java off the loop, and has the loop go on with what the call returned or threw. The loop has begun
     * something until it has. To be called on the loop's thread.
     *
     * @param call The call, which runs on a thread that may block with the propagated context of the call that makes
     *     it, as what follows it does
     * @param then What the loop does with the result, or with the failure, on the loop's thread
     * @param <T> The type of the result
     * @throws RejectedExecutionException If the executor of blocking calls takes no more
     */
    <T> void blocking(Callable<T> call, java.util.function.BiConsumer<@Nullable T, @Nullable Throwable> then) {
        requireEventLoop();
        PropagatedContext carried = JsPropagation.current();
        Callable<T> carriedCall = JsPropagation.carry(carried, call);
        blockingExecutor.execute(() -> {
            T result;
            try {
                result = carriedCall.call();
            } catch (Throwable e) {
                Throwable failure = unwrap(e);
                resumeUnlessClosed(carried, () -> finishing(() -> then.accept(null, failure)));
                return;
            }
            resumeUnlessClosed(carried, () -> finishing(() -> then.accept(result, null)));
        });
        began();
    }

    // As resume, from a thread that tells the loop of something it began: a loop that has closed is told nothing
    private void resumeUnlessClosed(@Nullable PropagatedContext context, Runnable task) {
        try {
            resume(context, task);
        } catch (RejectedExecutionException e) {
            // the loop has ended, and whatever waited on it
        }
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
            stage.whenComplete((value, failure) -> resumeOrFail(future, carried, () -> finishing(() -> {
                if (failure == null) {
                    complete(future, context.asValue(value), converter);
                } else {
                    future.completeExceptionally(unwrap(failure));
                }
            })));
            // the callback runs in a task after this one
            began();
        } else if (result.canInvokeMember("then")) {
            // a thenable that is no promise may call back more than once: what began is finished by the first call
            boolean[] settled = new boolean[1];
            result.invokeMember("then",
                (ProxyExecutable) arguments -> {
                    Value value = arguments.length > 0 ? arguments[0] : context.asValue(null);
                    // not inside this promise job: what waits for the future may call JavaScript again
                    resumeOrFail(future, carried, () -> finishing(settled, () -> complete(future, value, converter)));
                    return null;
                },
                (ProxyExecutable) arguments -> {
                    Throwable failure = rejection(arguments.length > 0 ? arguments[0] : null);
                    resumeOrFail(future, carried, () -> finishing(settled, () -> future.completeExceptionally(failure)));
                    return null;
                });
            // the promise settles in a task of its own, after this one
            began();
        } else {
            complete(future, result, converter);
        }
        return future;
    }

    // As resume, for what completes a future: one the loop that closed cannot complete fails, and nobody waits for it
    // for ever
    private void resumeOrFail(CompletableFuture<?> future, @Nullable PropagatedContext context, Runnable task) {
        try {
            resume(context, task);
        } catch (RejectedExecutionException e) {
            future.completeExceptionally(e);
        }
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
     * Says that the loop has begun something that ends in a task of its own: a call of Java waits for a promise, or
     * JavaScript awaits what Java gives later. To be called on the loop's thread, and followed by one call of
     * {@link #finished()} in the task that ends it.
     */
    void began() {
        unfinished.lazySet(unfinished.getPlain() + 1);
    }

    /**
     * Says that what {@link #began()} announced has ended. To be called on the loop's thread.
     */
    void finished() {
        // never below nothing: a source that said it ended twice would leave the loop never idle again
        int left = Math.max(0, unfinished.getPlain() - 1);
        unfinished.lazySet(left);
        if (left == 0 && !idleWaiters.isEmpty()) {
            List<Runnable> waiters = new ArrayList<>(idleWaiters);
            idleWaiters.clear();
            waiters.forEach(Runnable::run);
        }
    }

    /**
     * Runs what ends something that {@link #began()} announced, and says that it has ended once that has run: what
     * goes on in the same task, as the JavaScript after an {@code await}, may begin the next thing first, so that
     * the loop is not taken for idle between the two.
     *
     * @param end What settles the promise or completes the stage
     */
    void finishing(Runnable end) {
        try {
            end.run();
        } finally {
            finished();
        }
    }

    // As finishing(Runnable), for what may be ended more than once: only the first time counts
    private void finishing(boolean[] ended, Runnable end) {
        if (ended[0]) {
            end.run();
            return;
        }
        ended[0] = true;
        finishing(end);
    }

    /**
     * @return How many things the loop has begun and not finished, as far as the calling thread can tell
     */
    int unfinished() {
        return Math.max(0, unfinished.get());
    }

    /**
     * Waits for the loop to have nothing left to finish: it has run what was queued for it, no call of Java waits
     * for a promise of it, and its JavaScript awaits nothing of Java. A timer that has not fired is not waited for.
     *
     * @return A stage that completes on the loop's thread: with {@code true} if the loop had nothing to finish when
     *     it came to answer, and with {@code false} once it has finished what it had. A loop that takes no more
     *     tasks finishes nothing, and answers {@code true}.
     */
    CompletableFuture<Boolean> idle() {
        CompletableFuture<Boolean> idle = new CompletableFuture<>();
        try {
            // behind what the loop has queued, a wait included
            queue(() -> {
                if (unfinished.getPlain() <= 0) {
                    idle.complete(true);
                } else {
                    idleWaiters.add(() -> idle.complete(false));
                }
            });
        } catch (RejectedExecutionException e) {
            idle.complete(true);
        }
        return idle;
    }

    /**
     * Cancels the timers and closes the context, on the loop's thread.
     */
    @Override
    public void close() {
        if (closed.get()) {
            return;
        }
        Runnable close = () -> {
            timers.cancelAll();
            idleNow();
            modules.removeStandIns();
            if (isolatedBeans != null) {
                isolatedBeans.clear();
            }
            CURRENT.remove();
            try {
                ownedContexts.forEach(owned -> owned.close(true));
                ownedContexts.clear();
            } finally {
                context.close();
            }
        };
        try {
            if (inEventLoop()) {
                close.run();
                return;
            }
            try {
                CompletableFuture.runAsync(close, executor).join();
            } catch (RejectedExecutionException e) {
                // the executor has shut down, and the thread of the loop with it: the contexts are closed from here
                idleNow();
                cancel();
            }
        } finally {
            finishClose();
        }
    }

    // Whoever waits for the loop to finish what it had is told, on a loop that finishes nothing any more: it has
    // nothing unfinished from now on, so that one who asks again is answered at once
    private void idleNow() {
        unfinished.set(0);
        List<Runnable> waiters = new ArrayList<>(idleWaiters);
        idleWaiters.clear();
        waiters.forEach(Runnable::run);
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
            factory = context.eval(JsScript.FOLLOWING.source());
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
            known = context.eval(JsScript.INHERITANCE.source());
            inheritance = known;
        }
        return known;
    }

    // The object this loop has for a Java object that a Java method handed to TypeScript as it is: the object of a
    // bean, or a copy of data, which is made once for each Java object so that what is read twice is the same
    private @Nullable Object standsFor(Object java) {
        if (java instanceof JsBeanHolder holder) {
            // the one object of a bean that lives on another loop has no member this loop can read: it is read there
            JsBean bean = holder.micronautJsBean();
            return bean.elsewhere(this) ? null : bean.instance(this);
        }
        return standIns.copyOf(java, copied -> JsConversions.toJs(this, copied));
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
            known = context.eval(JsScript.JAVA_OBJECTS.source());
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
            tie = context.eval(JsScript.JAVA_TIE.source());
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

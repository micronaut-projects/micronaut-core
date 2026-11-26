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
import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.PolyglotException;
import org.graalvm.polyglot.Value;
import org.graalvm.polyglot.io.IOAccess;
import org.graalvm.polyglot.proxy.ProxyArray;
import org.graalvm.polyglot.proxy.ProxyExecutable;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;

/**
 * Runs the {@code main.ts} of an application: the module at the top of its sources, which says how the application
 * starts as the {@code main} method of a Java application does.
 *
 * <pre>{@code
 * import { Micronaut } from "java:io.micronaut.runtime";
 *
 * export default function main(args: string[]): void {
 *     Micronaut.build(...args).banner(false).defaultEnvironments("dev").start();
 * }
 * }</pre>
 *
 * <p>The module is evaluated, and its default export, if it is a function, is called with the arguments of the
 * command line. A number it returns, or a promise of it settles with, is the status the process ends with, which is
 * what a script or a command-line tool returns once it has closed its context.</p>
 *
 * <p>It runs before the application does, on the thread that started the JVM, in a context of JavaScript of its
 * own: there is no event loop yet, and the event loops of the application, once it has started, are other
 * contexts. So the module imports the Java API and none of the modules of the application, and asks the context it
 * started for a bean by a Java type. A call of a bean is carried to an event loop, and the thread waits for it; an
 * {@code await} of what such a call returns waits for it in the same way. There are no timers.</p>
 */
@Internal
final class JsMain {

    /** The module, by the path it is imported by. */
    static final String MODULE = "/main.js";

    private static final String RESOURCE = "META-INF/micronaut/typescript/modules/main.js";
    // What the build writes into a function that waits, see JsPropagation: here nothing else runs between an await
    // and what follows it, so there is no context to bring back
    private static final String COMPILED = """
        globalThis.__micronautContext = () => null;
        globalThis.__micronautResume = () => null;
        globalThis.__micronautValue = (value) => value;
        """;
    // Makes what a call of a bean returns awaitable: a stage of Java is given a then that waits for the stage on this
    // thread. GraalJS gives a Java object a prototype of its own, which is where the member is looked up.
    private static final String AWAITABLE = """
        (samples, isStage, settle) => {
            for (const sample of samples) {
                const prototype = Object.getPrototypeOf(sample);
                if (prototype === null || prototype === Object.prototype || prototype === Function.prototype || Object.hasOwn(prototype, 'then')) {
                    continue;
                }
                Object.defineProperty(prototype, 'then', {
                    configurable: true,
                    get() {
                        if (!isStage(this)) {
                            return undefined;
                        }
                        const stage = this;
                        return (onFulfilled, onRejected) => new Promise((resolve, reject) => settle(stage, resolve, reject)).then(onFulfilled, onRejected);
                    }
                });
            }
        }
        """;
    // Calls the default export, if it is a function, and says how what it returned settled
    private static final String CALL = """
        (namespace, args, settled) => {
            const main = namespace.default;
            if (typeof main !== 'function') {
                return false;
            }
            Promise.resolve(main(args)).then((value) => settled(true, value), (reason) => settled(false, reason));
            return true;
        }
        """;

    private JsMain() {
    }

    /**
     * @return The class loader that has the {@code main.ts} of the application, as the build compiled it, or
     *     {@code null} where the application has none
     */
    static @Nullable ClassLoader loader() {
        for (ClassLoader loader : new ClassLoader[] {Thread.currentThread().getContextClassLoader(), JsMain.class.getClassLoader()}) {
            if (loader != null && loader.getResource(RESOURCE) != null) {
                return loader;
            }
        }
        return null;
    }

    /**
     * Runs the module.
     *
     * @param modules The modules of the application
     * @param loader The class loader the module finds Java types with
     * @param args The arguments of the command line
     * @return The status the module asks the process to end with, or {@code null} where it asks for none: an
     *     application that goes on running returns nothing
     */
    static @Nullable Integer run(JsModuleFileSystem modules, @Nullable ClassLoader loader, String[] args) {
        // the module says how the application starts, before any configuration says what its JavaScript may reach
        modules.access(JsAccess.ALL);
        Context.Builder builder = Context.newBuilder("js")
            .allowIO(IOAccess.newBuilder().fileSystem(modules).build())
            .allowHostAccess(JsEventLoop.hostAccess(List.of()))
            .allowHostClassLookup(name -> true)
            .option("js.esm-eval-returns-exports", "true");
        if (loader != null) {
            builder.hostClassLoader(loader);
        }
        // Left open: what the module handed to Java, as a function or an object, may be called for as long as the
        // application runs
        Context context = builder.build();
        Object[] settled = new Object[2];
        try {
            context.eval("js", COMPILED);
            context.eval("js", JsProcess.SOURCE).executeVoid(
                (ProxyExecutable) arguments -> JsProcess.environment(null),
                JsProcess.platform(), JsProcess.arch(), ProcessHandle.current().pid(), System.getProperty("user.dir", "/"),
                (ProxyExecutable) arguments -> {
                    System.err.println("Uncaught in main.ts: " + JsExceptions.rejection(arguments.length == 0 ? null : arguments[0]));
                    return null;
                });
            context.eval("js", AWAITABLE).executeVoid(
                ProxyArray.fromArray(new Object(), (Runnable) () -> { }),
                (ProxyExecutable) arguments -> arguments[0].isHostObject() && arguments[0].asHostObject() instanceof CompletionStage<?>,
                (ProxyExecutable) arguments -> settle(arguments[0].asHostObject(), arguments[1], arguments[2]));
            Value namespace = context.eval(modules.importSource(MODULE)).getMember("default");
            String[] given = args.clone();
            boolean called = context.eval("js", CALL).execute(namespace, ProxyArray.fromArray((Object[]) given), (ProxyExecutable) arguments -> {
                settled[0] = arguments[0].asBoolean();
                settled[1] = arguments[1];
                return null;
            }).asBoolean();
            if (!called) {
                return null;
            }
        } catch (PolyglotException e) {
            throw new IllegalStateException("main.ts failed: " + e.getMessage() + ". It runs before the application does, with no event loop: it imports the "
                + "Java API and no module of the application, and asks the context it starts for the beans it calls", e);
        }
        if (settled[0] == null) {
            throw new IllegalStateException("main.ts returned a promise that nothing settled. It runs before the application does, with no event loop and no "
                + "timers: what it awaits is what a call of Java returns, as a method of a bean");
        }
        Value value = (Value) settled[1];
        if (!(boolean) settled[0]) {
            throw new IllegalStateException("main.ts failed: " + JsExceptions.rejection(value).getMessage(), JsExceptions.rejection(value));
        }
        return value.isNumber() && value.fitsInInt() ? value.asInt() : null;
    }

    // Waits on this thread for what a call of Java returned, and settles the promise of JavaScript with it
    private static @Nullable Object settle(CompletionStage<?> stage, Value resolve, Value reject) {
        try {
            resolve.executeVoid(stage.toCompletableFuture().get());
        } catch (ExecutionException | CompletionException e) {
            reject.executeVoid(e.getCause() != null ? e.getCause() : e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            reject.executeVoid(e);
        }
        return null;
    }
}

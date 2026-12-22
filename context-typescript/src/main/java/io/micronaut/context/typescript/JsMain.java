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
            .option("js.esm-eval-returns-exports", "true")
            .option(JsEventLoop.UNHANDLED_REJECTIONS, JsEventLoop.HANDLER);
        if (loader != null) {
            builder.hostClassLoader(loader);
        }
        // Left open where the module goes on: what it handed to Java, as a function or an object, may be called for
        // as long as the application runs. A module that failed, or that is done and gives the status the process
        // ends with, has nothing that is called any more.
        Context context = builder.build();
        Integer status;
        try {
            status = runIn(context, modules, args);
        } catch (RuntimeException | Error e) {
            context.close(true);
            throw e;
        }
        if (status != null) {
            context.close(true);
        }
        return status;
    }

    private static @Nullable Integer runIn(Context context, JsModuleFileSystem modules, String[] args) {
        @Nullable Object[] settled = new Object[2];
        try {
            context.eval(JsScript.MAIN_COMPILED.source());
            ProxyExecutable report = arguments -> {
                System.err.println("Uncaught in main.ts: " + JsExceptions.rejection(arguments.length == 0 ? null : arguments[0]));
                return null;
            };
            context.eval(JsScript.PROCESS.source()).executeVoid(
                (ProxyExecutable) arguments -> JsProcess.environment(null),
                JsProcess.platform(), JsProcess.arch(), ProcessHandle.current().pid(), System.getProperty("user.dir", "/"), report);
            // there is no task to wait for the end of: a promise that nothing handles once the call has ended is reported at once
            context.eval(JsScript.UNHANDLED_REJECTIONS.source()).executeVoid(report, (ProxyExecutable) arguments -> {
                arguments[0].executeVoid();
                return null;
            });
            context.eval(JsScript.MAIN_AWAITABLE.source()).executeVoid(
                ProxyArray.fromArray(new Object(), (Runnable) () -> { }),
                (ProxyExecutable) arguments -> arguments[0].isHostObject() && arguments[0].asHostObject() instanceof CompletionStage<?>,
                (ProxyExecutable) arguments -> settle(arguments[0].asHostObject(), arguments[1], arguments[2]));
            Value namespace = context.eval(modules.importSource(MODULE)).getMember("default");
            String[] given = args.clone();
            boolean called = context.eval(JsScript.MAIN_CALL.source()).execute(namespace, ProxyArray.fromArray((Object[]) given), (ProxyExecutable) arguments -> {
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
        if (!(settled[0] instanceof Boolean fulfilled) || !(settled[1] instanceof Value value)) {
            throw new IllegalStateException("main.ts returned a promise that nothing settled. It runs before the application does, with no event loop and no "
                + "timers: what it awaits is what a call of Java returns, as a method of a bean");
        }
        if (!fulfilled) {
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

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
import org.graalvm.polyglot.Source;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;

/**
 * The JavaScript the run time itself is written in: what defines the APIs of a context, and what the Java of an event
 * loop calls to do in JavaScript what only JavaScript can. Each script is a file among the resources of the module,
 * under {@code META-INF/micronaut/typescript/runtime}, where an editor reads it as JavaScript, and each file begins
 * with what it is and what it is given. The modules of Node.js are files beside them, see {@link JsNodeModules}.
 *
 * <p>The directories say what a script is for:</p>
 *
 * <ul>
 * <li>{@code globals}: the APIs a context has on its global object, which GraalJS leaves to whoever embeds it. Each
 * file is a function that defines them, called once for a context with what Java does for it.</li>
 * <li>{@code loop}: what an event loop uses to tie the objects of JavaScript to those of Java.</li>
 * <li>{@code main}: what runs the {@code main} of a project without an application, see {@link JsMain}.</li>
 * <li>{@code modules}: the modules the run time answers an import of with a text of its own.</li>
 * </ul>
 *
 * <p>A script is read when it is first asked for and kept: every context of every engine evaluates the same
 * {@link Source}, by which an engine finds the code it has compiled for another context. The event loops of a group
 * start together, on threads of their own, and the first of them reads the file while the others wait for it. A
 * native image has the files with everything else under {@code META-INF/micronaut}.</p>
 */
@Internal
enum JsScript {

    /**
     * Events, the signal of an abort, {@code performance}, the encoder and decoder of text, the random values of
     * {@code crypto}, {@code structuredClone}, {@code queueMicrotask} and the headers of the Fetch standard.
     */
    WEB_APIS("globals/web-apis.js"),
    /**
     * {@code URL} and {@code URLSearchParams}. Needs {@link #WEB_APIS}.
     */
    URL("globals/url.js"),
    /**
     * {@code fetch}, {@code Request}, {@code Response}, {@code ReadableStream}, {@code Blob}, {@code File} and
     * {@code FormData}. Needs {@link #WEB_APIS} and {@link #URL}.
     */
    FETCH("globals/fetch.js"),
    /**
     * {@code WritableStream}, {@code TransformStream} and what pipes a stream. Needs {@link #FETCH}.
     */
    STREAMS("globals/streams.js"),
    /**
     * {@code crypto.subtle} and {@code CryptoKey}, which compute with {@link JsCrypto}.
     */
    CRYPTO("globals/crypto.js"),
    /**
     * {@code process}, {@code self}, {@code navigator} and {@code reportError}, see {@link JsProcess}.
     */
    PROCESS("globals/process.js"),
    /**
     * {@code console} and the loggers of the module {@code micronaut}, see {@link JsConsole}.
     */
    CONSOLE("globals/console.js"),
    /**
     * The functions with which the Java of an event loop makes promises, objects and collections of JavaScript.
     */
    VALUES("loop/values.js"),
    /**
     * What makes a stage of Java awaitable and a publisher the subject of {@code for await}.
     */
    JAVA_INTEROP("loop/java-interop.js"),
    /**
     * What tells of a promise that is rejected and that nothing handles.
     */
    UNHANDLED_REJECTIONS("loop/unhandled-rejections.js"),
    /**
     * What hands the handler of a rejected promise what a catch block is handed.
     */
    REJECTION_HANDLERS("loop/rejection-handlers.js"),
    /**
     * What has a method marked {@link EveryLoop} called on every loop where JavaScript calls it.
     */
    EVERY_LOOP("loop/every-loop.js"),
    /**
     * What patches a module that is running, in a development mode.
     */
    MODULE_PATCHES("loop/module-patches.js"),
    /**
     * What keeps the Java object a JavaScript object stands for.
     */
    JAVA_OBJECTS("loop/java-objects.js"),
    /**
     * What ties an object of a class that extends a Java class to its Java object.
     */
    JAVA_TIE("loop/java-tie.js"),
    /**
     * What has a loop that waits for its turns ask for them with the context of its function, see {@link JsPropagation}.
     */
    KEPT_CONTEXT("loop/kept-context.js"),
    /**
     * What the functions that make the Java copies of data share, see {@link JsDataCopy}.
     */
    DATA_COPIES("loop/data-copies.js"),
    /**
     * What tells which properties of a copy that every event loop has were assigned.
     */
    SHARED_DATA("loop/shared-data.js"),
    /**
     * What makes the object that follows a bean behind a proxy.
     */
    FOLLOWING("loop/following.js"),
    /**
     * What reaches the methods an object has from its class.
     */
    INHERITANCE("loop/inheritance.js"),
    /**
     * What remembers the mapping of the class of an object, by its prototype.
     */
    CLASS_MAPPINGS("loop/class-mappings.js"),
    /**
     * What the build writes calls of into a function that waits, where there is no application.
     */
    MAIN_COMPILED("main/compiled.js"),
    /**
     * What makes a stage of Java awaitable where there is no event loop.
     */
    MAIN_AWAITABLE("main/awaitable.js"),
    /**
     * What calls the default export of {@code main}.
     */
    MAIN_CALL("main/call.js"),
    /**
     * The module the build has an emitted module import its helpers from. It is a module and no script: the loader
     * of a context is given its {@link #text()}.
     */
    HELPERS_MODULE("modules/micronaut-helpers.js");

    private static final String RESOURCES = "/META-INF/micronaut/typescript/runtime/";
    // the name a script has in a stack trace and to a debugger
    private static final String NAME_PREFIX = "micronaut:runtime/";

    private final String path;
    private volatile @Nullable String text;
    private final AtomicReference<@Nullable Source> source = new AtomicReference<>();

    JsScript(String path) {
        this.path = path;
    }

    /**
     * @return Where the file is, below {@code META-INF/micronaut/typescript/runtime}
     */
    String path() {
        return path;
    }

    /**
     * @return The JavaScript of the file
     */
    String text() {
        String read = text;
        if (read != null) {
            return read;
        }
        synchronized (this) {
            read = text;
            if (read != null) {
                return read;
            }
            try (InputStream stream = JsScript.class.getResourceAsStream(RESOURCES + path)) {
                if (stream == null) {
                    throw new IllegalStateException("The script [" + path + "] of the TypeScript run time is not among its resources");
                }
                read = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
            } catch (IOException e) {
                throw new UncheckedIOException("The script [" + path + "] of the TypeScript run time cannot be read", e);
            }
            text = read;
            return read;
        }
    }

    /**
     * @return The script, to evaluate in a context. What it evaluates to is what its file says.
     */
    Source source() {
        Source built = source.get();
        if (built != null) {
            return built;
        }
        synchronized (this) {
            built = source.get();
            if (built == null) {
                built = Source.newBuilder("js", text(), NAME_PREFIX + path).buildLiteral();
                source.set(built);
            }
            return built;
        }
    }
}

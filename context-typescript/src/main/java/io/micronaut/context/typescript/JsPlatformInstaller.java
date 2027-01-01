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
import io.micronaut.core.async.publisher.Publishers;
import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.Value;
import org.graalvm.polyglot.proxy.ProxyArray;
import org.graalvm.polyglot.proxy.ProxyExecutable;
import org.jspecify.annotations.Nullable;

import java.net.IDN;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayDeque;
import java.util.concurrent.CompletionStage;

/**
 * Installs Java interop hooks and Web/Node platform globals into GraalJS contexts owned by a {@link JsEventLoop}.
 */
@Internal
final class JsPlatformInstaller {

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
    private static final String TURNS_FUNCTION = "__micronautTurns";
    private static final String STORE_KEY_FUNCTION = "__micronautStoreKey";
    private static final String STORE_RUN_FUNCTION = "__micronautStoreRun";
    private static final String STORE_GET_FUNCTION = "__micronautStoreGet";
    private static final String RUN_IN_FUNCTION = "__micronautRunIn";
    private static final String CHECK_FAILED_FUNCTION = "__micronautCheckFailed";
    // what the build calls with the prototype of a class and the methods it marks @EveryLoop
    private static final String EVERY_LOOP_FUNCTION = "__micronautEveryLoop";
    private static final String GLOBAL_THIS = "globalThis.";
    // one generator for every context, which any loop's thread may use
    private static final SecureRandom RANDOM = new SecureRandom();

    private JsPlatformInstaller() {
    }

    /**
     * Makes Java stages awaitable, Java publishers iterable, and Java stand-ins readable from JavaScript.
     *
     * @param loop The event loop whose primary context is being initialized
     */
    static void interoperate(JsEventLoop loop) {
        Value installed = loop.context().eval(JsScript.JAVA_INTEROP.source()).execute(
            ProxyArray.fromArray(new Object(), (Runnable) () -> { }, new ArrayDeque<>()),
            (ProxyExecutable) arguments -> JsEventLoop.isAwaitable(arguments[0]),
            (ProxyExecutable) arguments -> loop.awaitableToPromise(arguments[0]),
            (ProxyExecutable) arguments -> JsEventLoop.isPublisher(arguments[0]),
            (ProxyExecutable) arguments -> JsPublisherIterator.subscribe(loop, JsEventLoop.publisherOf(arguments[0]), loop.viewOf(arguments[0])),
            (ProxyExecutable) arguments -> arguments[0].isHostObject()
                && (arguments[0].asHostObject() instanceof JsDataObject || arguments[0].asHostObject() instanceof JsBeanHolder),
            (ProxyExecutable) arguments -> loop.standsFor(arguments[0].asHostObject()),
            (ProxyExecutable) arguments -> loop.readElsewhere(arguments[0].asHostObject(), arguments[1].asString()));
        if (installed.asInt() == 0) {
            throw new IllegalStateException("GraalJS gives a Java object no prototype of its own: the option js.foreign-object-prototype must not be disabled");
        }
    }

    /**
     * Installs what a module of the application calls that needs no event loop: an event loop has it, and so has the
     * context of {@code main.ts}, which may import such a module.
     *
     * @param target The context to install it into
     */
    static void installShared(Context target) {
        // Names the Java type of an annotation that TypeScript declares: the build writes the call into its module
        target.eval("js", GLOBAL_THIS + JsModuleFileSystem.JAVA_TYPE_MEMBER + " = (annotation, type) => { if (typeof annotation === 'function') { "
            + "Object.defineProperty(annotation, '" + JsModuleFileSystem.JAVA_TYPE_MEMBER + "', { get: () => Java.type(type), configurable: true }); "
            // it is the class of the annotation where Java takes one, and answers what TypeScript may ask a class
            + "annotation.getName = () => type; annotation.getSimpleName = () => type.substring(Math.max(type.lastIndexOf('.'), type.lastIndexOf('$')) + 1); } };");
        // What the module node:async_hooks keeps a store with, see JsAsyncStorage
        Value global = target.getBindings("js");
        global.putMember(STORE_KEY_FUNCTION, (ProxyExecutable) arguments -> JsAsyncStorage.key());
        global.putMember(STORE_RUN_FUNCTION, (ProxyExecutable) arguments -> JsAsyncStorage.run(arguments[0], arguments[1], arguments[2]));
        global.putMember(STORE_GET_FUNCTION, (ProxyExecutable) arguments -> JsAsyncStorage.get(arguments[0]));
        global.putMember(RUN_IN_FUNCTION, (ProxyExecutable) arguments -> JsAsyncStorage.runIn(arguments[0], arguments[1]));
    }

    /**
     * Installs what an event loop offers a context beyond the language: its timers, runtime helpers, and the web APIs
     * the engine leaves to whoever embeds it. A timer runs its callback on the loop's thread, in the context the
     * callback belongs to.
     *
     * @param loop The owning event loop
     * @param target The context to install the platform into
     * @param timers The loop's timers
     * @param modules The module file system
     * @return The module patcher value if {@code target} is the primary context and modules are patchable, or {@code null}
     */
    static @Nullable Value installPlatform(JsEventLoop loop, Context target, JsTimers timers, JsModuleFileSystem modules) {
        Context primary = loop.context();
        boolean isPrimary = target.equals(primary);
        Value global = target.getBindings("js");
        timers.install(global);
        Value modulePatcher = modules.isPatchable() && isPrimary ? target.eval(JsScript.MODULE_PATCHES.source()) : null;
        installShared(target);
        // What a class extends in place of a Java class, which JavaScript cannot extend: the build writes the call
        // into the module. A constructor with a prototype of its own, which creates an ordinary object and takes no
        // part in creating the Java object: that one exists before any JavaScript object does.
        // The constructor is where super() of such a class ends up. Where TypeScript wrote new, no Java object
        // exists yet, and the object is given one here.
        global.putMember(ADOPT_FUNCTION, (ProxyExecutable) arguments -> {
            loop.adopt(arguments[0], arguments[1], arguments[2]);
            return null;
        });
        target.eval("js", GLOBAL_THIS + JAVA_BASE_FUNCTION + " = () => function (...args) { " + ADOPT_FUNCTION + "(this, new.target, args); };");
        // What a catch block caught. A Java method that throws hands JavaScript the Java exception, whatever it is.
        // The exception of an error class of TypeScript stands for an error: the one that was thrown, if it was
        // thrown on this loop, and otherwise a new error of the class. Anything else is what it was.
        global.putMember(CAUGHT_FUNCTION, (ProxyExecutable) arguments -> {
            Value caught = arguments[0];
            if (caught.isHostObject() && caught.asHostObject() instanceof JsError error && isPrimary) {
                return JsConversions.toJs(loop, error);
            }
            return caught;
        });
        // an error that nothing catches, as one a listener of an event throws, or that a promise nothing handles is
        // rejected with
        ProxyExecutable report = arguments -> {
            loop.uncaught(JsEventLoop.rejection(arguments.length == 0 ? null : arguments[0]));
            return null;
        };
        Value handled = target.eval(JsScript.UNHANDLED_REJECTIONS.source()).execute(report, (ProxyExecutable) arguments -> {
            Value tell = arguments[0];
            loop.afterTask(() -> {
                // a loop that has closed meanwhile has no context left to call it in
                if (loop.inEventLoop()) {
                    tell.executeVoid();
                }
            });
            return null;
        });
        // A handler of a rejected promise is no catch block, which the build writes the call into: so that it is given the
        // error of a class as a block is, a function handed to then for the rejection goes through the same call. A
        // handler given to catch is one, since catch calls then; an await is not, since a block catches what it throws
        target.eval(JsScript.REJECTION_HANDLERS.source()).executeVoid(global.getMember(CAUGHT_FUNCTION), handled);
        // What an await of a publisher of one result awaits: the build writes the call where the declarations say
        // the value is one, as what HttpClient.retrieve returns. A Java publisher is a promise of its first item;
        // anything else, such as the promise of an object a class is injected with, is what it was.
        global.putMember(SINGLE_FUNCTION, (ProxyExecutable) arguments -> {
            Value awaited = arguments[0];
            Object host = awaited.isHostObject() ? awaited.asHostObject() : null;
            if (isPrimary && host != null && !(host instanceof CompletionStage<?>) && Publishers.isConvertibleToPublisher(host)) {
                return loop.awaitableToPromise(awaited);
            }
            return awaited;
        });
        // What the build writes into a function that waits, so that it goes on after each await with the context of
        // its own call, see JsPropagation: the context as the function begins, what brings it back, a function that
        // answers its first argument, which is there for the order its arguments are evaluated in, and one that has
        // what a function reads turn by turn asked for its turns with that context
        global.putMember(CONTEXT_FUNCTION, (ProxyExecutable) arguments -> JsPropagation.current());
        global.putMember(RESUME_FUNCTION, (ProxyExecutable) arguments -> JsPropagation.resume(arguments[0]));
        target.eval("js", GLOBAL_THIS + VALUE_FUNCTION + " = (value) => value;");
        global.putMember(TURNS_FUNCTION, target.eval(JsScript.KEPT_CONTEXT.source()).execute(global.getMember(RESUME_FUNCTION)));
        // What the module micronaut calls where a schema refuses what a parameter marked @Checked was given
        global.putMember(CHECK_FAILED_FUNCTION, (ProxyExecutable) arguments -> {
            throw JsConversions.refused(arguments[0], arguments[1], arguments[2]);
        });
        // What the build writes into a module whose class marks methods @EveryLoop: a call of one from JavaScript goes
        // to the Java object of the bean, which calls the method on every loop, as a call from Java does
        global.putMember(EVERY_LOOP_FUNCTION, target.eval(JsScript.EVERY_LOOP.source()).execute((ProxyExecutable) arguments -> {
            Object java = isPrimary && JsHostAccess.isObject(arguments[0]) ? loop.javaObjectOf(arguments[0]) : null;
            return java instanceof JsBeanHolder ? java : null;
        }, (ProxyExecutable) arguments -> {
            JsEventLoopGroup loops = isPrimary ? loop.group() : null;
            if (loops == null) {
                return false;
            }
            // the class of this loop's application, which need not be the one that last started
            JsBean statics = loops.statics(arguments[0].asString(), arguments[1].asString());
            @Nullable Object[] given = new Object[(int) arguments[4].getArraySize()];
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
        target.eval(JsScript.WEB_APIS.source()).executeVoid(
            (ProxyExecutable) arguments -> (System.nanoTime() - created) / 1_000_000d,
            (ProxyExecutable) arguments -> JsEventLoop.toJsBytes(arguments[0].asString().getBytes(StandardCharsets.UTF_8)),
            (ProxyExecutable) arguments -> decodeUtf8(arguments[0], arguments.length > 1 && arguments[1].asBoolean()),
            (ProxyExecutable) arguments -> arguments[0].isHostObject() || arguments[0].isProxyObject(),
            (ProxyExecutable) arguments -> {
                byte[] bytes = new byte[arguments[0].asInt()];
                RANDOM.nextBytes(bytes);
                return JsEventLoop.toJsBytes(bytes);
            },
            report);
        target.eval(JsScript.URL.source()).executeVoid(
            (ProxyExecutable) arguments -> IDN.toASCII(arguments[0].asString(), IDN.ALLOW_UNASSIGNED));
        target.eval(JsScript.FETCH.source()).executeVoid(
            (ProxyExecutable) arguments -> httpClient(loop) != null,
            (ProxyExecutable) arguments -> fetch(loop, arguments),
            (ProxyExecutable) arguments -> JsEventLoop.toJsBytes(arguments[0].asString().getBytes(StandardCharsets.UTF_8)),
            (ProxyExecutable) arguments -> decodeUtf8(arguments[0], false),
            (ProxyExecutable) arguments -> {
                JsHttpClient client = httpClient(loop);
                return client == null || client.followsRedirects();
            });
        target.eval(JsScript.STREAMS.source()).executeVoid();
        target.eval(JsScript.CRYPTO.source()).executeVoid((ProxyExecutable) JsCrypto::call,
            (ProxyExecutable) arguments -> JsEventLoop.toJsBytes(arguments[0].asHostObject()));
        target.eval(JsScript.PROCESS.source()).executeVoid(
            (ProxyExecutable) arguments -> modules.access().environment(),
            JsProcess.platform(), JsProcess.arch(), ProcessHandle.current().pid(), System.getProperty("user.dir", "/"), report);
        if (JsConsole.isAvailable()) {
            // the context of the application imports the module; another context of the loop has no modules, and runs its text
            JsConsole.install(target.eval(JsScript.CONSOLE.source()),
                arguments -> isPrimary ? loop.importModule(JsNodeModules.path("util").toString()) : target.eval(JsNodeModules.utilSource()), created);
        }
        return modulePatcher;
    }

    // The client that sends what this loop fetches, where the application has one
    private static @Nullable JsHttpClient httpClient(JsEventLoop loop) {
        JsEventLoopGroup joined = loop.group();
        JsHttpClient client = joined == null ? null : joined.httpClient();
        return client != null && client.isAvailable() ? client : null;
    }

    private static Object fetch(JsEventLoop loop, Value... arguments) {
        JsHttpClient client = httpClient(loop);
        if (client == null) {
            throw new IllegalStateException("The application has no HTTP client");
        }
        String[] headers = new String[Math.toIntExact(arguments[2].getArraySize())];
        for (int i = 0; i < headers.length; i++) {
            headers[i] = arguments[2].getArrayElement(i).asString();
        }
        // what the response settles continues with the propagated context of the call that fetches, which the client
        // carries to what it tells the listener
        return client.send(loop, arguments[0].asString(), arguments[1].asString(), headers, arguments[3].isNull() ? null : JsHostAccess.toBytes(arguments[3]), arguments[4]);
    }

    // The text of bytes in UTF-8: what is no UTF-8 is a replacement character, or, where the decoding is fatal, null
    private static @Nullable String decodeUtf8(Value given, boolean fatal) {
        byte[] bytes = given.isHostObject() && given.asHostObject() instanceof byte[] java ? java : JsHostAccess.toBytes(given);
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
}

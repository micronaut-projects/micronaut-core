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

import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.Engine;
import org.graalvm.polyglot.HostAccess;
import org.graalvm.polyglot.PolyglotException;
import org.graalvm.polyglot.Value;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.function.Consumer;

/**
 * What GraalJS does with an exception that crosses between Java and JavaScript, in each direction, before the run
 * time does anything about it. The findings decide what the run time and the generated types have to add.
 */
class ExceptionInteropProbeTest {

    /** Thrown by the Java side of a probe. */
    public static final class Thrower {
        public Object unchecked(String message) {
            throw new IllegalStateException(message);
        }

        public Object checked(String message) throws IOException {
            throw new IOException(message);
        }

        public Object error(String message) {
            throw new AssertionError(message);
        }

        public Object call(Value function) {
            return function.execute();
        }
    }

    private static String describe(Throwable thrown) {
        if (thrown instanceof PolyglotException polyglot) {
            Value guest = polyglot.getGuestObject();
            return "PolyglotException host=" + polyglot.isHostException() + " guest=" + polyglot.isGuestException()
                + " internal=" + polyglot.isInternalError() + " exhausted=" + polyglot.isResourceExhausted()
                + " message=[" + polyglot.getMessage() + "]"
                + (polyglot.isHostException() ? " asHost=" + polyglot.asHostException().getClass().getName() : "")
                + (guest != null ? " guestObject meta=" + (guest.getMetaObject() != null ? guest.getMetaObject().getMetaSimpleName() : null)
                    + " isException=" + guest.isException() + " members=" + (guest.hasMembers() ? guest.getMemberKeys() : "none") : " no guest object")
                + " cause=" + polyglot.getCause()
                + " top=" + (polyglot.getStackTrace().length > 0 ? polyglot.getStackTrace()[0] : "none");
        }
        return thrown.getClass().getName() + " message=[" + thrown.getMessage() + "] cause=" + thrown.getCause();
    }

    private static void probe(Map<String, String> outcomes, String name, Context context, String script, Object... arguments) {
        String outcome;
        try {
            outcome = "returned " + context.eval("js", script).execute(arguments);
        } catch (Throwable thrown) {
            outcome = describe(thrown);
        }
        outcomes.put(name, outcome);
    }

    @Test
    void whatCrossesWithoutAHandler() {
        try (Context context = Context.newBuilder("js").allowHostAccess(HostAccess.ALL).allowHostClassLookup(name -> true).build()) {
            Map<String, String> outcomes = run("plain", context);
            // an error of JavaScript reaches Java with the object that was thrown, the class it is of and its own properties
            assertTrue(outcomes.get("js subclass").contains("guest=true"));
            assertTrue(outcomes.get("js subclass").contains("meta=NotFound"));
            assertTrue(outcomes.get("js subclass").contains("members=[id, name]"));
            // the cause an error names is not the cause of the Java exception
            assertTrue(outcomes.get("js cause").contains("cause=null"));
            // a Java exception that only passed through JavaScript arrives wrapped, whoever threw it
            assertTrue(outcomes.get("java unchecked through js").contains("host=true"));
            assertTrue(outcomes.get("java thrown by js").contains("asHost=java.lang.IllegalArgumentException"));
            // to JavaScript a Java exception is an Error, an object of its Java class, with a message, a name and a stack
            assertEquals("returned object | true | true | true | bad state | bad state | java.lang.IllegalStateException | string | java.lang.IllegalStateException: bad state | [object Object]",
                outcomes.get("java caught"));
            // a class of JavaScript cannot extend a Java exception
            assertTrue(outcomes.get("js extends java exception").contains("TypeError: protoParent is neither Object nor Null"));
            // an error of JavaScript that passes through Java comes back as the object it was
            assertEquals("returned true | true | true | gone", outcomes.get("js through java caught in js"));
        }
    }

    @Test
    void whatCrossesWithAHandlerThatRethrowsHostExceptions() {
        List<String> seen = new ArrayList<>();
        Consumer<PolyglotException> handler = exception -> {
            seen.add(exception.isHostException() ? "host" : "guest");
            if (exception.isHostException()) {
                Throwable host = exception.asHostException();
                if (host instanceof RuntimeException runtime) {
                    throw runtime;
                }
                if (host instanceof Error error) {
                    throw error;
                }
            }
        };
        try (Engine engine = Engine.newBuilder("js").option("engine.WarnInterpreterOnly", "false").exceptionHandler(handler).build();
             Context context = Context.newBuilder("js").engine(engine).allowHostAccess(HostAccess.ALL).allowHostClassLookup(name -> true).build()) {
            Map<String, String> outcomes = run("handler", context);
            // an unchecked Java exception arrives as itself: uncaught, rethrown by JavaScript, or thrown by JavaScript
            assertTrue(outcomes.get("java unchecked through js").startsWith("java.lang.IllegalStateException"));
            assertTrue(outcomes.get("java caught and rethrown").startsWith("java.lang.IllegalStateException"));
            assertTrue(outcomes.get("java thrown by js").startsWith("java.lang.IllegalArgumentException"));
            assertTrue(outcomes.get("java error through js").startsWith("java.lang.AssertionError"));
            // a checked one stays wrapped, and an error of JavaScript is not the handler's business
            assertTrue(outcomes.get("java checked through js").contains("asHost=java.io.IOException"));
            assertTrue(outcomes.get("js Error").contains("guest=true"));
        }
        assertTrue(seen.contains("host") && seen.contains("guest"));
    }

    private static Map<String, String> run(String mode, Context context) {
        Map<String, String> outcomes = new LinkedHashMap<>();
        Thrower thrower = new Thrower();
        // from JavaScript to Java
        probe(outcomes, "js Error", context, "() => { throw new Error('boom'); }");
        probe(outcomes, "js TypeError", context, "() => { null.x; }");
        probe(outcomes, "js subclass", context, "() => { class NotFound extends Error { constructor(id) { super('no ' + id); this.id = id; this.name = 'NotFound'; } } throw new NotFound(7); }");
        probe(outcomes, "js string", context, "() => { throw 'text'; }");
        probe(outcomes, "js object", context, "() => { throw { code: 1 }; }");
        probe(outcomes, "js cause", context, "() => { throw new Error('outer', { cause: new Error('inner') }); }");
        probe(outcomes, "js stack overflow", context, "() => { const f = () => f(); f(); }");
        // a Java exception passing through JavaScript untouched
        probe(outcomes, "java unchecked through js", context, "(t) => t.unchecked('bad state')", thrower);
        probe(outcomes, "java checked through js", context, "(t) => t.checked('bad io')", thrower);
        probe(outcomes, "java error through js", context, "(t) => t.error('bad assert')", thrower);
        // a Java exception caught in JavaScript
        probe(outcomes, "java caught", context, """
            (t) => { try { t.unchecked('bad state'); } catch (e) {
                const ISE = Java.type('java.lang.IllegalStateException');
                return [typeof e, e instanceof Error, e instanceof ISE, Java.isJavaObject(e), String(e.message), typeof e.getMessage === 'function' ? e.getMessage() : 'no getMessage',
                    String(e.name), typeof e.stack, String(e), Object.prototype.toString.call(e)].join(' | ');
            } }""", thrower);
        probe(outcomes, "java caught and rethrown", context, "(t) => { try { t.unchecked('bad state'); } catch (e) { throw e; } }", thrower);
        probe(outcomes, "java caught and wrapped", context, "(t) => { try { t.unchecked('bad state'); } catch (e) { throw new Error('wrapped', { cause: e }); } }", thrower);
        probe(outcomes, "java finally", context, "(t) => { try { t.unchecked('bad state'); } finally { globalThis.cleaned = true; } }", thrower);
        // a Java exception created and thrown by JavaScript
        probe(outcomes, "java thrown by js", context, "() => { const IAE = Java.type('java.lang.IllegalArgumentException'); throw new IAE('bad argument'); }");
        // can a class of JavaScript extend a Java exception?
        probe(outcomes, "js extends java exception", context, """
            () => { const RE = Java.type('java.lang.RuntimeException');
                class Mine extends RE { constructor(m) { super(m); } }
                throw new Mine('mine'); }""");
        // a JavaScript error passing through Java untouched, and caught again in JavaScript
        probe(outcomes, "js through java caught in js", context, """
            (t) => { class NotFound extends Error {} const thrown = new NotFound('gone');
                try { t.call(() => { throw thrown; }); } catch (e) { return [e === thrown, e instanceof NotFound, e instanceof Error, String(e.message)].join(' | '); } }""", thrower);
        // promises
        probe(outcomes, "rejection reason", context, """
            (t) => { let seen = 'pending';
                (async () => { try { t.unchecked('bad state'); } catch (e) { throw e; } })().catch(e => { seen = [Java.isJavaObject(e), e instanceof Error, String(e)].join(' | '); });
                return seen; }""", thrower);
        outcomes.forEach((name, outcome) -> System.out.println("EX " + mode + " " + name + " => " + outcome));
        return outcomes;
    }

    @Test
    void whatAnEventLoopHandsOn() throws Exception {
        // the calls a generated type makes today, on a loop and from another thread
        try (Engine engine = Engine.newBuilder("js").option("engine.WarnInterpreterOnly", "false").exceptionHandler(new JsExceptions(List.of())).build()) {
            java.util.concurrent.ScheduledExecutorService executor = java.util.concurrent.Executors.newSingleThreadScheduledExecutor();
            try {
                JsModuleFileSystem modules = new JsModuleFileSystem();
                modules.module("/app/thrower.js", """
                    export class Thrower {
                        constructor(java) { this.java = java; }
                        guest() { throw new RangeError('out of range'); }
                        host() { return this.java.unchecked('bad state'); }
                        thrown() { throw new (Java.type('java.lang.IllegalArgumentException'))('bad argument'); }
                        async later() { await Promise.resolve(); throw new RangeError('late'); }
                        async laterHost() { await Promise.resolve(); return this.java.unchecked('late state'); }
                    }
                    """);
                JsEventLoopGroup group = JsEventLoopGroup.create(engine, List.of(executor), modules, JsEventLoop.hostAccess(List.of()), null);
                JsBean bean = new JsBean(group, "/app/thrower.js", "Thrower", new Thrower());
                Map<String, String> outcomes = new LinkedHashMap<>();
                for (String method : List.of("guest", "host", "thrown")) {
                    outcomes.put("off-loop " + method, report(() -> bean.call(method, Object.class, new Object[0])));
                    outcomes.put("on-loop " + method, report(() -> group.loops().get(0).submit(() -> {
                        try {
                            return bean.call(method, Object.class, new Object[0]);
                        } catch (Throwable thrown) {
                            return describe(thrown);
                        }
                    }).get()).replace("returned ", ""));
                }
                for (String method : List.of("later", "laterHost")) {
                    outcomes.put("async " + method, report(() -> bean.callAsync(method, Object.class, new Object[0]).get()));
                }
                outcomes.forEach((name, outcome) -> System.out.println("EX loop " + name + " => " + outcome));
                // with the handler of the run time a Java exception is itself, on the loop and for a caller that was carried to it
                for (String caller : List.of("off-loop ", "on-loop ")) {
                    assertTrue(outcomes.get(caller + "host").startsWith("java.lang.IllegalStateException message=[bad state]"));
                    assertTrue(outcomes.get(caller + "thrown").startsWith("java.lang.IllegalArgumentException message=[bad argument]"));
                    // and an error of JavaScript is a Java exception made on the loop, which carries nothing of JavaScript away
                    assertTrue(outcomes.get(caller + "guest").startsWith("io.micronaut.context.typescript.JsError message=[RangeError: out of range]"));
                }
                // a rejected promise fails the stage with what a call that threw would have ended with
                assertTrue(outcomes.get("async later").startsWith("io.micronaut.context.typescript.JsError message=[RangeError: late]"));
                assertTrue(outcomes.get("async laterHost").startsWith("java.lang.IllegalStateException message=[late state]"));
                group.close();
            } finally {
                executor.shutdownNow();
            }
        }
    }

    private static String report(Callable<Object> call) {
        try {
            return "returned " + call.call();
        } catch (Throwable thrown) {
            Throwable cause = thrown instanceof java.util.concurrent.ExecutionException && thrown.getCause() != null ? thrown.getCause() : thrown;
            return describe(cause);
        }
    }
}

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
package io.micronaut.context.python;

import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.Engine;
import org.graalvm.polyglot.PolyglotException;
import org.graalvm.polyglot.Source;
import org.graalvm.polyglot.Value;
import org.graalvm.polyglot.proxy.ProxyExecutable;
import org.junit.jupiter.api.Test;

import java.util.Arrays;

import static io.micronaut.context.python.PythonContextRuntime.PYTHON;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GraalPyExceptionHandlerTest {

    @Test
    void originalExceptionIsRestoredOnlyInItsOwningContext() {
        try (Context owner = Context.newBuilder(PYTHON).allowAllAccess(true).build();
             Context other = Context.newBuilder(PYTHON).allowAllAccess(true).build()) {
            Value original = owner.eval(PYTHON, "ValueError('duplicate')");
            PythonBoom wrapper = new PythonBoom(original);
            owner.enter();
            try {
                assertSame(original, PythonExceptions.original(wrapper));
                assertNull(PythonExceptions.original(new IllegalStateException("java")));
                assertNull(PythonExceptions.original(new PythonBoom(owner.eval(PYTHON, "object()"))));
            } finally {
                owner.leave();
            }
            other.enter();
            try {
                assertNull(PythonExceptions.original(wrapper));
            } finally {
                other.leave();
            }
        }
    }

    @Test
    void interceptedCallsRaiseTheOriginalExceptionOutsideTheJavaFailureHandler() {
        try (Context context = Context.newBuilder(PYTHON).allowAllAccess(true).build()) {
            Value original = context.eval(PYTHON, "ValueError('duplicate')");
            PythonBoom wrapper = new PythonBoom(original);
            ProxyExecutable fail = args -> { throw wrapper; };
            Value wrap = PythonContextRuntime.helper(context, "__micronaut_intercepted_call");
            context.getBindings(PYTHON).putMember("original", original);
            context.getBindings(PYTHON).putMember("fixed", wrap.execute(context.eval(PYTHON, "lambda self, key='email': None"), fail));
            context.getBindings(PYTHON).putMember("variadic", wrap.execute(context.eval(PYTHON, "lambda self, *args: None"), fail));
            assertDoesNotThrow(() -> context.eval(PYTHON, """
                for call in (fixed, variadic):
                    try:
                        call()
                    except ValueError as error:
                        assert error is original
                        assert error.args == ('duplicate',)
                        assert error.__context__ is None
                        assert not error.__suppress_context__
                    else:
                        raise AssertionError('original exception was not raised')
                """));
        }
    }

    @Test
    void hostRuntimeExceptionsAreRethrownAcrossPythonBoundary() {
        try (Engine engine = GraalPyEngineFactory.buildPythonEngine();
             Context context = Context.newBuilder(PYTHON)
                 .allowAllAccess(true)
                 .engine(engine)
                 .build()) {
            context.getBindings(PYTHON).putMember("thrower", new Thrower());
            Value callback = context.eval(PYTHON, "lambda: thrower.throwRuntime()");

            IllegalStateException exception = assertThrows(IllegalStateException.class, callback::execute);

            assertEquals("boom", exception.getMessage());
        }
    }

    @Test
    void hostRuntimeExceptionsAreRethrownByContextHandler() {
        try (Engine engine = Engine.newBuilder()
                 .exceptionHandler(GraalPyExceptionHandler.RETHROW_HOST_RUNTIME_EXCEPTION)
                 .build();
             Context context = Context.newBuilder(PYTHON)
                 .allowAllAccess(true)
                 .engine(engine)
                 .exceptionHandler(GraalPyExceptionHandler.RETHROW_HOST_RUNTIME_EXCEPTION)
                 .build()) {
            context.getBindings(PYTHON).putMember("thrower", new Thrower());
            Value callback = context.eval(PYTHON, "lambda: thrower.throwRuntime()");

            IllegalStateException exception = assertThrows(IllegalStateException.class, callback::execute);

            assertEquals("boom", exception.getMessage());
        }
    }

    @Test
    void aJavaExceptionThrownFromPythonNamesThePythonCallSite() throws Exception {
        try (Engine engine = Engine.newBuilder()
                 .exceptionHandler(GraalPyExceptionHandler.RETHROW_HOST_RUNTIME_EXCEPTION)
                 .build();
             Context context = Context.newBuilder(PYTHON)
                 .allowAllAccess(true)
                 .engine(engine)
                 .exceptionHandler(GraalPyExceptionHandler.RETHROW_HOST_RUNTIME_EXCEPTION)
                 .build()) {
            Value handler = context.eval(Source.newBuilder(PYTHON, """
                from java.util import ArrayList

                def handle():
                    return ArrayList().get(5)

                handle
                """, "routes.py").build());

            IndexOutOfBoundsException exception = assertThrows(IndexOutOfBoundsException.class, handler::execute);

            Throwable callSite = Arrays.stream(exception.getSuppressed())
                .filter(GraalPyExceptionHandler.PythonCallSite.class::isInstance)
                .findFirst()
                .orElseThrow(() -> new AssertionError("no Python call site in " + Arrays.toString(exception.getSuppressed())));
            assertEquals("Python call site", callSite.getMessage());
            StackTraceElement top = callSite.getStackTrace()[0];
            assertEquals("routes.py", top.getFileName());
            assertEquals(4, top.getLineNumber());
            assertEquals("handle", top.getMethodName());
            // the frames are not added a second time when the same exception passes through another Python call
            Value again = context.eval(PYTHON, "lambda f: f()");
            ProxyExecutable throwsItAgain = arguments -> {
                throw exception;
            };
            IndexOutOfBoundsException rethrown = assertThrows(IndexOutOfBoundsException.class, () -> again.execute(throwsItAgain));
            assertSame(exception, rethrown);
            assertEquals(1, Arrays.stream(rethrown.getSuppressed()).filter(GraalPyExceptionHandler.PythonCallSite.class::isInstance).count());
            // it is not reported as an exception the application suppressed
            assertEquals(0, PythonExceptions.suppressed(rethrown).length);
        }
    }

    @Test
    void guestRuntimeExceptionsAreRethrownAsGeneratedWrappers() {
        try (Engine engine = Engine.newBuilder()
                 .exceptionHandler(GraalPyExceptionHandler.RETHROW_HOST_RUNTIME_EXCEPTION)
                 .build();
             Context context = Context.newBuilder(PYTHON)
                 .allowAllAccess(true)
                 .engine(engine)
                 .exceptionHandler(GraalPyExceptionHandler.RETHROW_HOST_RUNTIME_EXCEPTION)
                 .build()) {
            context.getBindings(PYTHON).putMember("pythonBoomClass", PythonBoom.class.getName());
            context.eval(PYTHON, """
                import java
                RuntimeException = java.type("java.lang.RuntimeException")

                class PythonBoom(RuntimeException):
                    pass

                PythonBoom.__module__ = pythonBoomClass

                def raise_boom():
                    raise PythonBoom()
                """);
            Value callback = context.getBindings(PYTHON).getMember("raise_boom");

            PythonBoom exception = assertThrows(PythonBoom.class, callback::execute);

            assertEquals("PythonBoom", exception.asPolyglotValue().getMetaObject().getMetaSimpleName());
        }
    }

    /**
     * The thread context class loader may not see the generated classes of the application, for
     * example on a thread of a library pool: the wrapper is then resolved through the class loader of
     * the installed application runtime.
     */
    @Test
    void generatedWrappersResolveThroughTheApplicationLoaderTheThreadLoaderCannotSee() {
        try (Engine engine = Engine.newBuilder()
                 .exceptionHandler(GraalPyExceptionHandler.RETHROW_HOST_RUNTIME_EXCEPTION)
                 .build();
             Context context = Context.newBuilder(PYTHON)
                 .allowAllAccess(true)
                 .engine(engine)
                 .exceptionHandler(GraalPyExceptionHandler.RETHROW_HOST_RUNTIME_EXCEPTION)
                 .build()) {
            context.getBindings(PYTHON).putMember("pythonBoomClass", PythonBoom.class.getName());
            context.eval(PYTHON, """
                import java
                RuntimeException = java.type("java.lang.RuntimeException")

                class PythonBoom(RuntimeException):
                    pass

                PythonBoom.__module__ = pythonBoomClass

                def raise_boom():
                    raise PythonBoom()
                """);
            Value callback = context.getBindings(PYTHON).getMember("raise_boom");
            ClassLoader blind = new ClassLoader(null) { };
            assertThrows(ClassNotFoundException.class, () -> Class.forName(PythonBoom.class.getName(), false, blind));
            PythonApplicationRuntime runtime = new PythonApplicationRuntime(context, PythonBoom.class.getClassLoader());
            Thread thread = Thread.currentThread();
            ClassLoader previous = thread.getContextClassLoader();
            PythonApplicationRuntime.install(runtime);
            thread.setContextClassLoader(blind);
            try {
                RuntimeException thrown = assertThrows(RuntimeException.class, callback::execute);

                // compared by class: a failure message must not render a host adapter of the closed context
                assertEquals(PythonBoom.class, thrown.getClass());
                assertEquals("PythonBoom", ((PythonBoom) thrown).asPolyglotValue().getMetaObject().getMetaSimpleName());
            } finally {
                thread.setContextClassLoader(previous);
                PythonApplicationRuntime.uninstall(runtime);
            }
        }
    }

    @Test
    void javaExceptionsCanBeCaughtAsPythonBaseException() {
        try (Context context = Context.newBuilder(PYTHON)
                 .allowAllAccess(true)
                 .build()) {
            context.getBindings(PYTHON).putMember("thrower", new Thrower());
            context.eval(PYTHON, """
                def catch_broad():
                    try:
                        thrower.throwRuntime()
                    except BaseException as e:
                        return e.getMessage()
                """);
            Value callback = context.getBindings(PYTHON).getMember("catch_broad");

            assertEquals("boom", callback.execute().asString());
        }
    }

    @Test
    void javaExceptionsCanBeCaughtAsJavaExceptionTypes() {
        try (Engine engine = GraalPyEngineFactory.buildPythonEngine();
             Context context = Context.newBuilder(PYTHON)
                 .allowAllAccess(true)
                 .engine(engine)
                 .exceptionHandler(GraalPyExceptionHandler.RETHROW_HOST_RUNTIME_EXCEPTION)
                 .build()) {
            context.getBindings(PYTHON).putMember("thrower", new Thrower());
            context.eval(PYTHON, """
                import java
                IllegalStateException = java.type("java.lang.IllegalStateException")

                def catch_exact():
                    try:
                        thrower.throwRuntime()
                    except IllegalStateException as e:
                        return e.getMessage()
                """);
            Value callback = context.getBindings(PYTHON).getMember("catch_exact");

            assertEquals("boom", callback.execute().asString());
        }
    }

    /**
     * A Java exception that Python creates and raises crosses back to Java with Truffle bookkeeping in
     * its suppressed exceptions: {@code HostException.wrap} shares the lazy guest stack trace with the
     * host throwable by attaching a {@code TruffleStackTrace.LazyStackTrace} to it. That entry is not
     * an exception the application suppressed, and a serializer rendering the suppressed exceptions of
     * an error response fails on it, for example the problem+json body provider with
     * {@code No serializable introspection present for type LazyStackTrace}.
     */
    @Test
    void truffleBookkeepingIsNotReportedAmongTheSuppressedExceptions() {
        try (Engine engine = GraalPyEngineFactory.buildPythonEngine();
             Context context = Context.newBuilder(PYTHON)
                 .allowAllAccess(true)
                 .engine(engine)
                 .exceptionHandler(GraalPyExceptionHandler.RETHROW_HOST_RUNTIME_EXCEPTION)
                 .build()) {
            context.eval(PYTHON, """
                import java
                IllegalStateException = java.type("java.lang.IllegalStateException")

                def raise_java():
                    raise IllegalStateException("boom")
                """);
            Value callback = context.getBindings(PYTHON).getMember("raise_java");

            IllegalStateException exception = assertThrows(IllegalStateException.class, callback::execute);

            assertEquals("boom", exception.getMessage());
            // Truffle attaches its guest stack trace to the host throwable and it cannot be taken off again;
            // Micronaut adds the Python call site for logs
            assertEquals(2, exception.getSuppressed().length, Arrays.toString(exception.getSuppressed()));
            assertTrue(PythonExceptions.isTruffleStackTrace(exception.getSuppressed()[0]),
                "the attached entry: " + Arrays.toString(exception.getSuppressed()));
            assertInstanceOf(GraalPyExceptionHandler.PythonCallSite.class, exception.getSuppressed()[1]);
            assertEquals(0, PythonExceptions.suppressed(exception).length,
                "reported suppressed exceptions: " + Arrays.toString(PythonExceptions.suppressed(exception)));
        }
    }

    /**
     * The exceptions the application itself suppressed are not lost when the throwable crosses Python.
     */
    @Test
    void genuineSuppressedExceptionsSurviveTheCrossing() {
        try (Engine engine = GraalPyEngineFactory.buildPythonEngine();
             Context context = Context.newBuilder(PYTHON)
                 .allowAllAccess(true)
                 .engine(engine)
                 .exceptionHandler(GraalPyExceptionHandler.RETHROW_HOST_RUNTIME_EXCEPTION)
                 .build()) {
            context.getBindings(PYTHON).putMember("thrower", new Thrower());
            Value callback = context.eval(PYTHON, "lambda: thrower.throwWithSuppressed()");

            IllegalStateException exception = assertThrows(IllegalStateException.class, callback::execute);

            assertEquals("boom", exception.getMessage());
            Throwable[] suppressed = PythonExceptions.suppressed(exception);
            assertEquals(1, suppressed.length, "reported suppressed exceptions: " + Arrays.toString(suppressed));
            assertEquals("closed badly", suppressed[0].getMessage());
        }
    }

    @Test
    void returnsAnExceptionAlreadyMappedByTheContextHandler() {
        PythonBoom[] mapped = new PythonBoom[1];
        try (Context context = Context.newBuilder(PYTHON)
            .exceptionHandler(exception -> {
                throw mapped[0];
            })
            .build()) {
            Value guest = context.eval(PYTHON, "RuntimeError('native')");
            mapped[0] = new PythonBoom(guest);

            assertSame(mapped[0], GraalPyExceptionHandler.toHostThrowable(guest));
            assertSame(guest, mapped[0].asPolyglotValue());
        }
    }

    @Test
    void preservesOperationalFailuresFromTheContextHandler() {
        IllegalStateException failure = new IllegalStateException("mapping failed");
        try (Context context = Context.newBuilder(PYTHON)
            .exceptionHandler(exception -> {
                throw failure;
            })
            .build()) {
            Value guest = context.eval(PYTHON, "RuntimeError('native')");

            assertSame(failure, assertThrows(IllegalStateException.class,
                () -> GraalPyExceptionHandler.toHostThrowable(guest)));
        }
    }

    @Test
    void preservesHostThrowableIdentity() {
        IllegalArgumentException host = new IllegalArgumentException("host");
        try (Context context = Context.newBuilder(PYTHON).allowAllAccess(true).build()) {
            assertSame(host, GraalPyExceptionHandler.toHostThrowable(context.asValue(host)));
        }
    }

    @Test
    void retainsPolyglotExceptionsForUnmappedNativeBuiltins() {
        try (Context context = Context.newBuilder(PYTHON).build()) {
            Value guest = context.eval(PYTHON, "ValueError('native')");

            PolyglotException exception = assertInstanceOf(PolyglotException.class,
                GraalPyExceptionHandler.toHostThrowable(guest));
            assertTrue(exception.isGuestException());
            assertTrue(exception.getMessage().contains("native"));
        }
    }

    @Test
    void aCompiledRaiseCreatesTheGeneratedClassItNames() {
        try (Context context = Context.newBuilder(PYTHON).build()) {
            Value guest = context.eval(PYTHON, "RuntimeError('compiled')");

            PythonBoom created = assertInstanceOf(PythonBoom.class, GraalPyExceptionHandler.raised(PythonBoom.class, guest));
            assertSame(guest, created.asPolyglotValue());
        }
    }

    /**
     * A compiled {@code except} catches the generated class the compiled raise names: any other
     * exception thrown in its place would pass the handlers silently.
     */
    @Test
    void aCompiledRaiseOfAGeneratedClassThatCannotBeCreatedIsRefusedByName() {
        try (Context context = Context.newBuilder(PYTHON).build()) {
            Value guest = context.eval(PYTHON, "RuntimeError('compiled')");

            IllegalStateException noConstructor = assertThrows(IllegalStateException.class,
                () -> GraalPyExceptionHandler.raised(WithoutValueConstructor.class, guest));
            assertTrue(noConstructor.getMessage().contains("[" + WithoutValueConstructor.class.getName() + "]")
                && noConstructor.getMessage().contains("no public constructor"), noConstructor.getMessage());

            IllegalStateException notCoercible = assertThrows(IllegalStateException.class,
                () -> GraalPyExceptionHandler.raised(NotCoercible.class, guest));
            assertTrue(notCoercible.getMessage().contains("[" + NotCoercible.class.getName() + "]")
                && notCoercible.getMessage().contains("ValueCoercible"), notCoercible.getMessage());
        }
    }

    public static final class Thrower {
        public void throwRuntime() {
            throw new IllegalStateException("boom");
        }

        public void throwWithSuppressed() {
            IllegalStateException exception = new IllegalStateException("boom");
            exception.addSuppressed(new IllegalArgumentException("closed badly"));
            throw exception;
        }
    }

    public static final class WithoutValueConstructor extends RuntimeException implements ValueCoercible {
        @Override
        public Value asPolyglotValue() {
            throw new UnsupportedOperationException();
        }
    }

    public static final class NotCoercible extends RuntimeException {
        public NotCoercible(Value value) {
            super(value.toString());
        }
    }

    public static final class PythonBoom extends RuntimeException implements ValueCoercible {
        private final Value value;

        public PythonBoom(Value value) {
            this.value = value;
        }

        @Override
        public Value asPolyglotValue() {
            return value;
        }
    }
}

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

import io.micronaut.core.annotation.Internal;
import io.micronaut.core.annotation.UsedByGeneratedCode;
import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.PolyglotException;
import org.graalvm.polyglot.Value;
import org.jspecify.annotations.Nullable;

/**
 * Support for the Java classes generated for Python exceptions that extend a Java exception class.
 * <p>
 * At runtime such a Python class is a plain Python exception whose {@code args} hold the arguments
 * of its {@code super().__init__(...)} call. The generated Java class reads them back through these
 * helpers to call the matching Java super constructor, so the message, the cause and any other
 * state of the Java base class survive the crossing into Java.
 *
 * @since 5.2.0
 */
@Internal
public final class PythonExceptions {

    private static final String ARGS = "args";
    private static final String CAUSE = "__cause__";
    private static final String CONTEXT = "__context__";
    private static final String STR_HELPER = "builtin:str";
    /**
     * The bookkeeping Truffle attaches to a host throwable that crosses guest frames. The class is
     * package private to {@code com.oracle.truffle.api}, so it is recognised by name.
     */
    private static final String TRUFFLE_LAZY_STACK_TRACE = "com.oracle.truffle.api.TruffleStackTrace$LazyStackTrace";
    private static final Throwable[] NO_SUPPRESSED = new Throwable[0];

    private PythonExceptions() {
    }

    /**
     * Whether a suppressed exception is Truffle bookkeeping rather than an exception the application
     * suppressed.
     * <p>
     * A Java exception that Python creates and raises is wrapped by Truffle, which shares the guest
     * frames it unwinds through with the host throwable by attaching a
     * {@code TruffleStackTrace.LazyStackTrace} to it as a suppressed exception. That entry carries no
     * message and no stack trace of its own, it is not an exception the application suppressed, and a
     * serializer rendering the suppressed exceptions of an error response has nothing to write for it:
     * the problem+json body of a Java problem raised from Python failed with
     * {@code No serializable introspection present for type LazyStackTrace} and the client saw a 500.
     *
     * @param suppressed A suppressed exception
     * @return {@code true} when the entry is Truffle's guest stack trace
     * @since 5.2.4
     */
    public static boolean isTruffleStackTrace(@Nullable Throwable suppressed) {
        return suppressed != null && TRUFFLE_LAZY_STACK_TRACE.equals(suppressed.getClass().getName());
    }

    private static boolean isBookkeeping(Throwable suppressed) {
        return isTruffleStackTrace(suppressed) || suppressed instanceof GraalPyExceptionHandler.PythonCallSite;
    }

    /**
     * The exceptions the application suppressed on a throwable that crossed Python.
     * <p>
     * {@link Throwable#getSuppressed()} of a Java exception that crossed Python also reports Truffle's
     * guest stack trace (see {@link #isTruffleStackTrace(Throwable)}). The entry cannot be taken off the
     * throwable: {@link Throwable#addSuppressed(Throwable)} and {@link Throwable#getSuppressed()} are
     * final, there is no removal, and the field behind them is in {@code java.base/java.lang}, which is
     * not open. This is the view of the suppressed exceptions without it, for code that reports or
     * serializes them; the genuine entries keep their order. The Python call site Micronaut records on a
     * Java exception thrown below Python code is left out as well: it is there for logs, not an
     * exception the application suppressed.
     *
     * @param throwable The throwable
     * @return The suppressed exceptions of the application
     * @since 5.2.4
     */
    public static Throwable[] suppressed(Throwable throwable) {
        Throwable[] all = throwable.getSuppressed();
        int genuine = 0;
        for (Throwable suppressed : all) {
            if (!isBookkeeping(suppressed)) {
                genuine++;
            }
        }
        if (genuine == all.length) {
            return all;
        }
        if (genuine == 0) {
            return NO_SUPPRESSED;
        }
        Throwable[] kept = new Throwable[genuine];
        int index = 0;
        for (Throwable suppressed : all) {
            if (!isBookkeeping(suppressed)) {
                kept[index++] = suppressed;
            }
        }
        return kept;
    }

    /**
     * Returns the original Python exception carried by a Java failure when it belongs to the calling
     * Python context. A proxy must raise this object on the Python side to preserve its type,
     * identity and traceback. Exceptions from another context retain their Java representation.
     *
     * @param failure The failure returning through a Java proxy
     * @return The original Python exception, or {@code null}
     * @since 5.2.22
     */
    public static @Nullable Value original(Throwable failure) {
        Value guest = null;
        if (failure instanceof ValueCoercible coercible) {
            guest = coercible.asPolyglotValue();
        } else if (failure instanceof PolyglotException polyglot && polyglot.isGuestException()) {
            guest = polyglot.getGuestObject();
        }
        return guest != null && PythonCoercion.isValueInContext(guest, Context.getCurrent()) && guest.isException()
            ? guest : null;
    }

    /**
     * Positional argument {@code index} of the Python exception ({@code exception.args[index]}).
     *
     * @param exception The Python exception
     * @param index The argument index
     * @return The argument, or {@code null} when the exception has fewer arguments
     */
    @UsedByGeneratedCode
    public static @Nullable Value argument(Value exception, int index) {
        Value args = arguments(exception);
        if (args == null || index < 0 || index >= args.getArraySize()) {
            return null;
        }
        return args.getArrayElement(index);
    }

    /**
     * Positional argument {@code index} of the Python exception for a primitive parameter of the
     * Java super constructor, which cannot take a missing or {@code None} argument.
     *
     * @param exception The Python exception
     * @param index The argument index
     * @param parameterType The name of the primitive parameter type
     * @return The argument
     * @throws IllegalArgumentException When the exception has fewer arguments or the argument is {@code None}
     */
    @UsedByGeneratedCode
    public static Value primitiveArgument(Value exception, int index, String parameterType) {
        Value argument = argument(exception, index);
        if (argument == null || argument.isNull()) {
            throw new IllegalArgumentException("Argument " + index + " of the super().__init__(...) call of Python exception ["
                + exception.getMetaObject() + "] is " + (argument == null ? "missing" : "None")
                + ", but the matching parameter of the Java super constructor is of the primitive type [" + parameterType + "]");
        }
        return argument;
    }

    /**
     * Positional argument {@code index} of the Python exception as a string: the value itself when
     * it is a string, its {@code str()} otherwise, the way a Python exception message reads.
     *
     * @param exception The Python exception
     * @param index The argument index
     * @return The argument, or {@code null} when the exception has fewer arguments or the argument is {@code None}
     */
    @UsedByGeneratedCode
    public static @Nullable String argumentAsString(Value exception, int index) {
        return asString(argument(exception, index));
    }

    /**
     * The message of the Python exception: {@code str(exception)} when the exception carries
     * arguments, {@code null} otherwise (a Python exception raised without arguments has an empty
     * message, a Java exception a {@code null} one).
     *
     * @param exception The Python exception
     * @return The message, or {@code null}
     */
    @UsedByGeneratedCode
    public static @Nullable String message(Value exception) {
        Value args = arguments(exception);
        if (args == null || args.getArraySize() == 0) {
            return null;
        }
        return asString(exception);
    }

    /**
     * The message {@link #message(Value)} reads from a Python exception created with the given
     * arguments by a class whose {@code str()} is {@code BaseException.__str__}, computed without
     * creating it: {@code null} without arguments, the {@code str()} of a single argument, the
     * {@code repr()} of the tuple of several. A compiled raise of such a class creates the generated
     * Java exception alone, with this message; its Python exception is created when it is first needed.
     *
     * @param arguments The arguments of the exception: strings, integers, floats, booleans or {@code null} (None)
     * @return The message, or {@code null}
     * @since 5.3.0
     */
    @UsedByGeneratedCode
    public static @Nullable String argumentsMessage(@Nullable Object[] arguments) {
        if (arguments.length == 0) {
            return null;
        }
        if (arguments.length == 1) {
            return PythonStatic.str(arguments[0]);
        }
        return PythonStatic.repr(PythonStatic.tuple(arguments));
    }

    /**
     * The exception a generated bridge method declaring checked exceptions rethrows for the
     * exception of its Python call: a host exception of one of the declared types (raised in Python,
     * or thrown by a Java method the Python code called), or the generated Java exception of a
     * Python exception class extending one of the declared types. Any other Python exception is
     * reported as the {@link PolyglotException} itself.
     *
     * @param exception The exception of the Python call
     * @param generatedClass The generated class of the bridge method, whose class loader loads the generated exceptions
     * @param declaredTypes The checked exception types the bridge method declares
     * @return The exception to rethrow, or {@code null} when the Python exception is none of them
     */
    @UsedByGeneratedCode
    public static @Nullable Throwable declared(PolyglotException exception, Class<?> generatedClass, Class<?>... declaredTypes) {
        return GraalPyExceptionHandler.toDeclaredException(exception, generatedClass.getClassLoader(), declaredTypes);
    }

    /**
     * Attach the Python cause ({@code raise ... from cause}, or the exception being handled when the
     * exception was raised inside an {@code except} block) to the generated Java exception when the
     * cause is a Java exception and the Java exception has no cause yet.
     *
     * @param throwable The generated Java exception
     * @param exception The Python exception it was created from
     */
    @UsedByGeneratedCode
    public static void attachCause(Throwable throwable, Value exception) {
        if (throwable.getCause() != null) {
            return;
        }
        Throwable cause = hostCause(exception, CAUSE, true);
        if (cause == null) {
            // the exception handled when this one was raised: attached when it is a Java exception,
            // a Python one would need to be raised again to be represented in Java
            cause = hostCause(exception, CONTEXT, false);
        }
        if (cause == null || cause == throwable) {
            return;
        }
        try {
            throwable.initCause(cause);
        } catch (IllegalStateException | IllegalArgumentException e) {
            // the base class fixed the cause in its constructor; keep it
        }
    }

    /**
     * {@code str(value)}: the value itself when it is a string, its Python {@code str()} otherwise.
     *
     * @param value The value
     * @return The string, or {@code null} for {@code None}
     */
    @UsedByGeneratedCode
    public static @Nullable String asString(@Nullable Value value) {
        if (value == null || value.isNull()) {
            return null;
        }
        if (value.isString()) {
            return value.asString();
        }
        Context context = value.getContext();
        if (context == null) {
            return value.toString();
        }
        Value str = PythonContextRegistry.state(context).helpers.computeIfAbsent(STR_HELPER, key -> context.eval(PythonContextRuntime.PYTHON, "str"));
        return str.execute(value).asString();
    }

    private static @Nullable Value arguments(@Nullable Value exception) {
        if (exception == null || !exception.hasMembers() || !exception.hasMember(ARGS)) {
            return null;
        }
        Value args = exception.getMember(ARGS);
        if (args == null || !args.hasArrayElements()) {
            return null;
        }
        return args;
    }

    private static @Nullable Throwable hostCause(Value exception, String member, boolean guestExceptions) {
        if (!exception.hasMembers() || !exception.hasMember(member)) {
            return null;
        }
        Value cause = exception.getMember(member);
        if (PythonConversion.isNone(cause)) {
            return null;
        }
        if (!guestExceptions && !(cause.isHostObject() && cause.asHostObject() instanceof Throwable)) {
            return null;
        }
        return GraalPyExceptionHandler.toHostThrowable(cause);
    }
}

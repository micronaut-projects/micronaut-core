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
import org.graalvm.polyglot.PolyglotException;
import org.graalvm.polyglot.SourceSection;
import org.graalvm.polyglot.Value;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * What the run time does with an exception as it leaves JavaScript for Java. It is the exception handler of the
 * engine, as the Python run time gives its engine one.
 *
 * <p>GraalJS hands Java every exception of a call into JavaScript as a {@link PolyglotException}. A Java exception
 * that only passed through JavaScript, because no JavaScript caught it or because JavaScript created and threw it,
 * is rethrown as the exception it is, so that the handlers of the application recognise it. An error of JavaScript
 * becomes a {@link JsError} on the loop it was thrown on: the generated type of its class where the build wrote
 * one, with the properties of the error, and a plain one otherwise. Its cause is carried over.</p>
 */
@Internal
final class JsExceptions implements Consumer<PolyglotException> {

    private static final int MAX_CAUSES = 16;
    // the class a frame of JavaScript is given in a stack trace of Java
    private static final String GUEST_FRAME = "<js>";

    private final List<JsExceptionMapping<?>> mappings;
    private final @Nullable JsModuleFileSystem modules;

    /**
     * @param mappings The Java exceptions the build wrote for the error classes of the application
     */
    JsExceptions(List<JsExceptionMapping<?>> mappings) {
        this(mappings, null);
    }

    /**
     * @param mappings The Java exceptions the build wrote for the error classes of the application
     * @param modules The modules of the application, which know the line of the TypeScript source every line of
     *     JavaScript was emitted for, or {@code null} to name the lines of the JavaScript
     */
    JsExceptions(List<JsExceptionMapping<?>> mappings, @Nullable JsModuleFileSystem modules) {
        this.mappings = List.copyOf(mappings);
        this.modules = modules;
    }

    /**
     * Throws an exception as it is, a checked one too, where the method that throws it declares none.
     *
     * @param failure The exception
     * @param <E> The type the compiler takes the exception for
     * @return Nothing: it always throws. Declared so that the caller can write {@code throw sneak(failure)}.
     * @throws E The exception
     */
    @SuppressWarnings("unchecked")
    static <E extends Throwable> RuntimeException sneak(Throwable failure) throws E {
        throw (E) failure;
    }

    @Override
    public void accept(PolyglotException exception) {
        if (exception.isHostException()) {
            Throwable host = exception.asHostException();
            withSourceFrames(host, exception);
            if (host instanceof RuntimeException runtime) {
                throw runtime;
            }
            if (host instanceof Error error) {
                throw error;
            }
            // A checked exception is rethrown as itself too. TypeScript has no checked exceptions, so a method of it
            // lets out whatever the Java method it calls throws, as a method of Kotlin does: the handlers of the
            // application then recognise the exception, where they would not recognise what wraps it.
            throw sneak(host);
        }
        if (!exception.isGuestException() || exception.isCancelled() || exception.isExit() || exception.isInterrupted()
            || exception.isInternalError() || exception.isResourceExhausted() || exception.isSyntaxError() || exception.isIncompleteSource()) {
            // not something the application threw
            return;
        }
        Value thrown = exception.getGuestObject();
        if (thrown == null) {
            return;
        }
        JsError error = toJava(thrown, exception.getMessage(), 0);
        error.setStackTrace(stackTrace(exception));
        throw error;
    }

    // A Java exception that passed through JavaScript is given the frames of the TypeScript it passed through, among
    // its own, so that a failed assertion or a log names the line of the source. An exception that has them
    // already, from a call into JavaScript further down, keeps what it has.
    private void withSourceFrames(Throwable host, PolyglotException exception) {
        if (modules == null) {
            return;
        }
        for (StackTraceElement frame : host.getStackTrace()) {
            if (GUEST_FRAME.equals(frame.getClassName())) {
                return;
            }
        }
        StackTraceElement[] frames = stackTrace(exception);
        for (StackTraceElement frame : frames) {
            if (GUEST_FRAME.equals(frame.getClassName())) {
                host.setStackTrace(frames);
                return;
            }
        }
    }

    // The frames of the exception, those of JavaScript naming the TypeScript source and the line that was written
    private StackTraceElement[] stackTrace(PolyglotException exception) {
        if (modules == null) {
            return exception.getStackTrace();
        }
        List<StackTraceElement> frames = new ArrayList<>();
        for (PolyglotException.StackFrame frame : exception.getPolyglotStackTrace()) {
            StackTraceElement element = frame.toHostFrame();
            SourceSection location = frame.isGuestFrame() ? frame.getSourceLocation() : null;
            String module = element.getFileName();
            if (location != null && location.hasLines() && module != null) {
                JsSourceLines lines = modules.sourceLines(module);
                int line = lines == null ? 0 : lines.line(location.getStartLine(), location.getStartColumn());
                if (lines != null && line > 0) {
                    element = new StackTraceElement(element.getClassName(), element.getMethodName(), lines.source(), line);
                }
            }
            frames.add(element);
        }
        return frames.toArray(StackTraceElement[]::new);
    }

    // The Java exception of something JavaScript threw, with its cause
    @SuppressWarnings("resource") // the loop is the run time's, which closes it
    private JsError toJava(Value thrown, @Nullable String description, int depth) {
        JsError error = null;
        if (JsEventLoop.current() != null && JsEventLoop.isObject(thrown)) {
            // the mapping of the most derived class the error is of, as an object of a class is known by elsewhere:
            // the conversion of a class hands an error of a class it knows extends it to that class, and the classes
            // that are compiled later are among the mappings too
            JsExceptionMapping<?> found = null;
            for (JsExceptionMapping<?> mapping : mappings) {
                if ((found == null || found.targetType().isAssignableFrom(mapping.targetType())) && mapping.isInstance(thrown)) {
                    found = mapping;
                }
            }
            if (found != null) {
                error = found.convert(thrown);
            }
        }
        if (error == null) {
            // as JavaScript writes the error: its name and its message
            String described = description != null ? description : thrown.toString();
            error = new JsError(described);
            error.micronautThrown(thrown);
            error.micronautDescribed(described);
        }
        if (thrown.hasMembers() && depth < MAX_CAUSES) {
            Value cause = thrown.getMember("cause");
            if (cause != null && !cause.isNull()) {
                Throwable javaCause = cause.isHostObject() && cause.asHostObject() instanceof Throwable host ? host
                    : cause.isException() ? toJava(cause, null, depth + 1) : null;
                if (javaCause != null && javaCause != error && error.getCause() == null) {
                    try {
                        error.initCause(javaCause);
                    } catch (IllegalStateException e) {
                        // the exception was given its cause as it was created, which stays
                    }
                }
            }
        }
        return error;
    }

    /**
     * What a promise was rejected with, as Java is told of it: the Java exception JavaScript let through or threw on
     * as it is, and an error of JavaScript as the exception a call that threw it would have ended with.
     *
     * @param reason The reason, or {@code null} for none
     * @return The failure
     */
    static Throwable rejection(@Nullable Value reason) {
        if (reason == null || reason.isNull()) {
            return new JsRejectionException("undefined");
        }
        if (reason.isHostObject() && reason.asHostObject() instanceof Throwable failure && !reason.isException()) {
            return failure;
        }
        if (reason.isException()) {
            // thrown again, the handler of the engine is handed it with the frames it was thrown through: a Java
            // exception is given those of the TypeScript source
            try {
                throw reason.throwException();
            } catch (PolyglotException thrown) {
                // an engine without this handler, which hands the Java exception over wrapped
                return thrown.isHostException() ? thrown.asHostException() : thrown;
            } catch (Throwable thrown) {
                // a checked exception of Java included, which is thrown as itself
                return thrown;
            }
        }
        return new JsRejectionException(reason.toString());
    }
}

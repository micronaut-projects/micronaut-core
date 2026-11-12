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
import org.graalvm.polyglot.Value;
import org.jspecify.annotations.Nullable;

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

    private final List<JsExceptionMapping<?>> mappings;

    /**
     * @param mappings The Java exceptions the build wrote for the error classes of the application
     */
    JsExceptions(List<JsExceptionMapping<?>> mappings) {
        this.mappings = List.copyOf(mappings);
    }

    @Override
    public void accept(PolyglotException exception) {
        if (exception.isHostException()) {
            Throwable host = exception.asHostException();
            if (host instanceof RuntimeException runtime) {
                throw runtime;
            }
            if (host instanceof Error error) {
                throw error;
            }
            // a checked exception stays wrapped, since the call into JavaScript declares none
            return;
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
        error.setStackTrace(exception.getStackTrace());
        throw error;
    }

    // The Java exception of something JavaScript threw, with its cause
    private JsError toJava(Value thrown, @Nullable String description, int depth) {
        JsError error = null;
        if (JsEventLoop.current() != null && JsEventLoop.isObject(thrown)) {
            for (JsExceptionMapping<?> mapping : mappings) {
                if (mapping.isInstance(thrown)) {
                    // the conversion of a class hands an error of a class that extends it to that class
                    error = mapping.convert(thrown);
                    break;
                }
            }
        }
        if (error == null) {
            // as JavaScript writes the error: its name and its message
            error = new JsError(description != null ? description : thrown.toString());
            error.micronautThrown(thrown);
            error.micronautDescribed(description != null ? description : thrown.toString());
        }
        if (thrown.hasMembers() && depth < MAX_CAUSES) {
            Value cause = thrown.getMember("cause");
            if (cause != null && !cause.isNull()) {
                Throwable javaCause = cause.isHostObject() && cause.asHostObject() instanceof Throwable host ? host
                    : cause.isException() ? toJava(cause, null, depth + 1) : null;
                if (javaCause != null && javaCause != error) {
                    error.initCause(javaCause);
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
        if (reason.isHostObject() && reason.asHostObject() instanceof Throwable failure) {
            return failure;
        }
        if (reason.isException()) {
            try {
                throw reason.throwException();
            } catch (RuntimeException | Error thrown) {
                return thrown;
            }
        }
        return new JsRejectionException(reason.toString());
    }
}

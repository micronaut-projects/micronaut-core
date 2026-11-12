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

import java.util.function.Consumer;

/**
 * What the run time does with an exception as it leaves JavaScript for Java.
 *
 * <p>GraalJS hands Java every exception of a call into JavaScript as a {@link PolyglotException}, the Java exception
 * that only passed through JavaScript included: one a Java method threw and no JavaScript caught, and one JavaScript
 * created and threw itself. The engine is therefore given {@link #RETHROW_HOST_EXCEPTION}, as the Python run time
 * gives its engine the same, so that such an exception arrives as the exception it is and the handlers of the
 * application recognise it.</p>
 */
@Internal
final class JsExceptions {

    /**
     * Rethrows a Java exception that passed through JavaScript as itself. A checked exception stays wrapped, since
     * the call into JavaScript declares none; an error of JavaScript is left as it is.
     */
    static final Consumer<PolyglotException> RETHROW_HOST_EXCEPTION = JsExceptions::rethrowHostException;

    private JsExceptions() {
    }

    private static void rethrowHostException(PolyglotException exception) {
        if (exception.isHostException()) {
            Throwable host = exception.asHostException();
            if (host instanceof RuntimeException runtime) {
                throw runtime;
            }
            if (host instanceof Error error) {
                throw error;
            }
        }
    }

    /**
     * What a promise was rejected with, as Java is told of it: the Java exception JavaScript let through or threw on
     * as it is, and an error of JavaScript as the exception a call that threw it would have ended with, which keeps
     * the error, its message and where it was thrown.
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

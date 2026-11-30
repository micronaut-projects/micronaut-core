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

import io.micronaut.core.annotation.Experimental;
import io.micronaut.core.annotation.UsedByGeneratedCode;
import org.graalvm.polyglot.Value;
import org.jspecify.annotations.Nullable;

/**
 * An error of TypeScript, as Java sees it. An error thrown in JavaScript reaches Java as this exception, made on the
 * event loop it was thrown on, so that nothing of JavaScript leaves the loop with it. A TypeScript class that
 * extends {@code Error} and is exported by its module has a generated Java type that extends this class, with the
 * properties of the class, which Java catches and handles by its type.
 *
 * <p>The exception remembers the object that was thrown. Handed back to TypeScript on the same loop, as the argument
 * of an error handler or the reason a promise is rejected with, it is that object again.</p>
 *
 * @since 5.4.0
 */
@Experimental
@UsedByGeneratedCode
public class JsError extends RuntimeException {

    private @Nullable String thrownName;
    private @Nullable String thrownMessage;
    // the object that was thrown, which belongs to the loop it was thrown on
    private transient @Nullable Value thrown;

    /**
     * Creates an error that Java throws: a generated type calls this from the constructor of its class.
     */
    public JsError() {
    }

    /**
     * @param message The message
     */
    public JsError(@Nullable String message) {
        super(message);
    }

    /**
     * @return The {@code name} of the error, which is {@code Error} unless the class or the error says otherwise
     */
    public String getName() {
        return thrownName != null ? thrownName : "Error";
    }

    @Override
    public @Nullable String getMessage() {
        return thrownMessage != null ? thrownMessage : super.getMessage();
    }

    /**
     * Keeps the message the constructor of a generated type was given.
     *
     * @param message The message
     */
    protected final void micronautMessage(@Nullable String message) {
        this.thrownMessage = message;
    }

    /**
     * Takes the name and the message of the error that was thrown, and remembers the error. Called on the thread of
     * the loop the error belongs to, by the generated conversion of a type and by the run time.
     *
     * @param error The error
     */
    public final void micronautThrown(Value error) {
        this.thrown = error;
        if (error.hasMembers()) {
            Value name = error.getMember("name");
            if (name != null && name.isString()) {
                this.thrownName = name.asString();
            }
            Value message = error.getMember("message");
            if (message != null && message.isString()) {
                this.thrownMessage = message.asString();
            }
        }
    }

    // An error of a class the build wrote no type for reads as JavaScript writes it, its name before its message
    final void micronautDescribed(String description) {
        this.thrownMessage = description;
    }

    /**
     * @param loop A loop. To be called on its thread.
     * @return The error that was thrown, if it was thrown on that loop, or {@code null}
     */
    public final @Nullable Value micronautThrown(JsEventLoop loop) {
        Value error = thrown;
        return error != null && loop.context().equals(error.getContext()) ? error : null;
    }
}

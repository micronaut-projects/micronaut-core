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

import io.micronaut.context.polyglot.PolyglotValueConverter;
import io.micronaut.core.annotation.Internal;
import org.graalvm.polyglot.Value;
import org.jspecify.annotations.Nullable;

/**
 * The Java copy of an object of a data class, made by JavaScript. Java reading each property of a JavaScript object
 * enters the JavaScript context once a property; a function of JavaScript that calls the constructor of the Java type
 * once, with every property, makes the copy where a call into Java costs little. The build writes the function,
 * beside the copy Java makes itself, and the generated {@code fromPolyglotValue} asks it first.
 *
 * <p>The function is evaluated once on each event loop. It is given the class of JavaScript, the Java type and the
 * converters of the properties it does not convert itself, and returns the copy, or {@code null} for anything that
 * is not an object of exactly that class, which the generated code then converts as before.</p>
 */
@Internal
public final class JsDataCopy {

    private final String module;
    private final String exportName;
    private final Class<?> javaType;
    private final String source;
    private final Class<?>[] nested;
    private final PolyglotValueConverter<?>[] converters;

    /**
     * @param module The absolute path of the module of the class
     * @param exportName The name the class is exported with
     * @param javaType The generated Java type of the class
     * @param source The function, which takes the class, the Java type, the Java types of the data it copies by their
     *     own functions and the converters, and returns the function that copies
     * @param nested The Java types of data classes whose objects the function copies by their own functions
     * @param converters The converters the function calls for the properties it does not convert itself
     */
    public JsDataCopy(String module, String exportName, Class<?> javaType, String source, Class<?>[] nested, PolyglotValueConverter<?>... converters) {
        this.module = module;
        this.exportName = exportName;
        this.javaType = javaType;
        this.source = source;
        this.nested = nested;
        this.converters = converters;
    }

    /**
     * Makes the Java copy of a value in JavaScript.
     *
     * @param value A value of the loop the calling thread runs
     * @return The Java copy of the value, or {@code null} where it is not an object of exactly the class, or the
     *     thread runs no loop
     */
    public @Nullable Object copy(Value value) {
        JsEventLoop loop = JsEventLoop.current();
        if (loop == null) {
            return null;
        }
        Value copied = loop.dataCopy(this).execute(value);
        return copied.isHostObject() ? copied.asHostObject() : null;
    }

    /**
     * The function of this class, which the function of another data class calls for a property of this one, on the
     * loop it runs.
     *
     * @return The function that copies an object of this class, for the loop of the calling thread
     */
    public Value function() {
        JsEventLoop loop = JsEventLoop.current();
        if (loop == null) {
            throw new IllegalStateException("A JavaScript object is copied on its event loop");
        }
        return loop.dataCopy(this);
    }

    /**
     * Evaluates the function on a loop.
     *
     * @param loop The loop the function is evaluated on
     * @return The function that copies, for the loop
     */
    Value evaluate(JsEventLoop loop) {
        Object[] arguments = new Object[3 + converters.length];
        arguments[0] = loop.exported(module, exportName);
        arguments[1] = javaType;
        arguments[2] = nested;
        System.arraycopy(converters, 0, arguments, 3, converters.length);
        return loop.eval(source).execute(arguments);
    }
}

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

/**
 * How TypeScript creates an object of a class that extends a Java class. JavaScript cannot extend a Java class, so
 * such an object is two: a JavaScript object, and a Java object of the type the build wrote for the class, which is
 * what extends the Java class. Where Micronaut creates a bean, the Java object comes first. Where TypeScript writes
 * {@code new}, the JavaScript object does, and this creates the Java object for it as the constructor of the class
 * calls {@code super()}, with what it passes.
 *
 * @param <T> The Java type of the class
 * @since 5.4.0
 */
@Experimental
@UsedByGeneratedCode
public interface JsJavaBaseMapping<T> extends JsClassMapping<T> {

    /**
     * @param type A class of the event loop the calling thread runs
     * @return Whether it is the class this is the mapping of
     */
    boolean isClass(Value type);

    /**
     * Creates the Java object of a JavaScript object that is being created, and ties the two.
     *
     * @param object The JavaScript object, of the event loop the calling thread runs
     * @param arguments What the constructor of the class passes to {@code super()}, as an array of JavaScript
     * @return The Java object
     */
    T adopt(Value object, Value arguments);
}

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
import org.jspecify.annotations.Nullable;

import java.util.List;

/**
 * Implemented by the Java type generated for a TypeScript class that is given a Java object with blocking methods,
 * or with methods that are given data or return it. The build numbers those methods and writes the call of each, so
 * that nothing is found by reflection when the application runs.
 *
 * <p>A method may return a Java object that hands out data in turn, as a repository returns a page. The build knows
 * the type the method declares, with its type arguments, so it numbers the methods of that type as well, and what
 * the method returned is given to TypeScript as a view of it.</p>
 *
 * @since 5.4.0
 */
@Experimental
@UsedByGeneratedCode
public interface JsBlockingCalls {

    /**
     * Calls a method of a Java object. A blocking method runs on a thread that may block, never on an event loop.
     *
     * @param method The number the build gave the method
     * @param target The Java object: one the class was given, or one a method of such an object returned
     * @param arguments The arguments, already converted to the types the method declares
     * @return What the method returned
     * @throws Exception What the method threw
     */
    @Nullable Object blockingCall(int method, Object target, List<?> arguments) throws Exception;

    /**
     * Describes the methods of a Java object that a method returned, for the view TypeScript is given of it.
     *
     * @param view The number the build gave the type the method declares to return
     * @param target The object the method returned
     * @return The object with its methods
     */
    default JsBlockingMethods blockingView(int view, Object target) {
        throw new IllegalArgumentException("Not a view of " + getClass().getName() + ": " + view);
    }
}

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

/**
 * The functional interfaces of Java that the TypeScript of an application may hand a function to: those the
 * declarations of the Java types offer a function for. The build writes one implementation for each compilation.
 *
 * <p>A function belongs to the event loop it was created on. Java may call it from any thread, so each of these
 * interfaces is given the function as an object that carries the call to that loop. It is an object of the interface
 * like any other of Java, with the default methods the interface has, also where TypeScript is handed it again.</p>
 *
 * @since 5.4.0
 */
@Experimental
@UsedByGeneratedCode
public interface JsFunctionTypes {

    /**
     * Lists the interfaces. One that the class path of the build had and that of the application lacks is left
     * out: what the build writes goes on to the next when the class of one cannot be loaded.
     *
     * @param to What is told of each interface
     */
    void list(Listed to);

    /**
     * Makes an object of an interface that this lists.
     *
     * @param type The binary name of the interface
     * @param call What its method calls
     * @return The object, or null where this does not list the interface
     */
    @Nullable Object function(String type, Call call);

    /**
     * A function of TypeScript as the method of an interface calls it.
     */
    @FunctionalInterface
    interface Call {

        /**
         * Calls the function on its loop.
         *
         * @param arguments What the method was given
         * @param <R> The type the method returns
         * @return What the function returned, as that type
         */
        <R> @Nullable R call(@Nullable Object[] arguments);
    }

    /**
     * What is told of each interface.
     */
    @FunctionalInterface
    interface Listed {

        /**
         * @param type The interface
         * @param parameters The number of parameters of its method
         * @param returns The type its method returns, without type arguments
         */
        void add(Class<?> type, int parameters, Class<?> returns);

        /**
         * Names a Java type that TypeScript is given a view of in place of an object it is injected with, or a type
         * such a type extends or implements. A view that TypeScript hands to a Java method is the Java object again
         * where the method declares that type.
         *
         * @param type The type
         */
        default void view(Class<?> type) {
        }
    }
}

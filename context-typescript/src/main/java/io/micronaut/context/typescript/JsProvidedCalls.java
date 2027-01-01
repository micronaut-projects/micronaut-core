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
 * Implemented by the Java type generated for a TypeScript class that leaves methods to the framework, where such a
 * method is given data, or a list or a map. TypeScript calls the method on its own object and reaches the Java
 * implementation. The build knows the type of every parameter, so it writes the call with each argument copied to
 * Java as the type says. The implementation is then handed Java objects that any thread may read, where the engine
 * alone would hand it a view of the JavaScript array or map, which is good on the event loop only.
 *
 * @since 5.4.0
 */
@Experimental
@UsedByGeneratedCode
public interface JsProvidedCalls {

    /**
     * Calls a method the framework implements. Runs on the event loop that TypeScript called it on.
     *
     * @param method The number the build gave the method
     * @param arguments The arguments as JavaScript gave them
     * @return What the method returned
     * @throws Exception What the method threw
     */
    @Nullable Object providedCall(int method, Value[] arguments) throws Exception;
}

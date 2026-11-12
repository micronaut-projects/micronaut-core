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
import org.jspecify.annotations.Nullable;

import java.util.List;

/**
 * Implemented by the Java type generated for a TypeScript class that is given a Java object with blocking methods.
 * The build numbers those methods and writes the call of each, so that nothing is found by reflection when the
 * application runs.
 */
@Experimental
public interface JsBlockingCalls {

    /**
     * Calls a blocking method. Runs on a thread that may block, never on an event loop.
     *
     * @param method The number the build gave the method
     * @param arguments The arguments, already converted to the types the method declares
     * @return What the method returned
     * @throws Exception What the method threw
     */
    @Nullable Object blockingCall(int method, List<?> arguments) throws Exception;
}

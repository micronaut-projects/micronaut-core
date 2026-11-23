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
import io.micronaut.runtime.Micronaut;

/**
 * The entry point of an application whose beans are written in TypeScript, which have no {@code main} method:
 *
 * <pre>{@code java -cp ... io.micronaut.context.typescript.TypeScriptApplication -micronaut.server.port=8081}</pre>
 *
 * <p>It starts the application as {@link Micronaut#run(String...)} does. An application that configures how it is
 * started has a class of its own in Java.</p>
 *
 * @since 5.4.0
 */
@Experimental
public final class TypeScriptApplication {

    private TypeScriptApplication() {
    }

    /**
     * @param args The arguments of the command line
     */
    public static void main(String[] args) {
        Micronaut.run(args);
    }
}

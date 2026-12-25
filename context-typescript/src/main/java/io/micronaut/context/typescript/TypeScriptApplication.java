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
 * <p>An application that has a {@code main.ts} at the top of its sources is started by it: the module is evaluated,
 * and its default export, if it is a function, is called with the arguments, as the {@code main} method of a Java
 * application is. It builds and starts the application with the builder of {@link Micronaut}, or starts a context
 * with no server, calls a bean and returns the status the process ends with, as a script or a command-line tool
 * does. See {@link JsMain} for what such a module can do. An application without one is started as
 * {@link Micronaut#run(String...)} starts it.</p>
 *
 * <p>What starts the application in a process of its own and waits for it to serve, as a tool that runs tests
 * against it does, sets {@code micronaut.server.port} to {@code -1} and {@value #SERVER_ADDRESS_FILE} to a file the
 * application writes the address of its server to, such as {@code http://localhost:53124}, once it listens:</p>
 *
 * <pre>{@code java -Dmicronaut.server.port=-1 -Dmicronaut.typescript.server-address-file=build/server-address -cp ... io.micronaut.context.typescript.TypeScriptApplication}</pre>
 *
 * <p>The file appears whole, and only once the server accepts connections: a port that another process took in the
 * meantime is never mistaken for the application's. What reads it deletes the file before it starts the application,
 * so that it does not read the address of one that ran before.</p>
 *
 * @since 5.4.0
 */
@Experimental
public final class TypeScriptApplication {

    /**
     * The property that names the file the application writes the address of its server to once it listens.
     */
    public static final String SERVER_ADDRESS_FILE = JsConfiguration.PREFIX + ".server-address-file";

    private TypeScriptApplication() {
    }

    /**
     * @param args The arguments of the command line
     */
    @SuppressWarnings("UnnecessaryModifier") // dev mode finds the method with getMethod, which sees public ones only
    public static void main(String[] args) {
        ClassLoader loader = JsMain.loader();
        if (loader == null) {
            Micronaut.run(args);
            return;
        }
        Integer status = JsMain.run(JsModuleFileSystem.ofClassPath(loader), loader, args);
        if (status != null) {
            // what a script returned once it was done: the event loops of a context it left open would keep the JVM
            System.exit(status);
        }
    }
}

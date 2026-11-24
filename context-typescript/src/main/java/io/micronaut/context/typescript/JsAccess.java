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
import org.jspecify.annotations.Nullable;

import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;

/**
 * What the JavaScript of an application may reach beyond the objects it is handed: the Java classes it may look up
 * by name, and the variables of the environment that {@code process.env} has. By default it is every class the
 * application can load and every variable, which is what the application itself may reach.
 *
 * <p>Limiting the classes that are looked up is no sandbox. The host access of the contexts is unrestricted, so
 * JavaScript that holds a Java object calls every public method of it, those of reflection included.</p>
 */
@Internal
final class JsAccess {

    /**
     * Every class and every variable of the environment.
     */
    static final JsAccess ALL = new JsAccess(null, null);

    // What the run time itself looks up by name, in the JavaScript the build writes: the copies of data make lists
    private static final Set<String> RUN_TIME_CLASSES = Set.of("java.util.ArrayList");

    private final @Nullable Predicate<String> declared;
    private final @Nullable List<String> variables;

    private JsAccess(@Nullable Predicate<String> declared, @Nullable List<String> variables) {
        this.declared = declared;
        this.variables = variables;
    }

    /**
     * @param configuration How the TypeScript of the application runs
     * @param modules The modules of the application, which know the Java types the build listed for them
     * @return What the configuration lets JavaScript reach
     */
    static JsAccess of(JsConfiguration configuration, JsModuleFileSystem modules) {
        Collection<String> named = configuration.getProcessEnv();
        return new JsAccess(
            configuration.getHostClassLookup() == JsConfiguration.HostClassLookup.DECLARED ? modules::declares : null,
            named == null ? null : named.stream().distinct().toList());
    }

    /**
     * @param className The name of a Java class that JavaScript looks up, as {@code Java.type} is given it
     * @return Whether it may
     */
    boolean allowsHostClass(String className) {
        Predicate<String> listed = declared;
        return listed == null || RUN_TIME_CLASSES.contains(className) || listed.test(className);
    }

    /**
     * @return The variables of the environment that {@code process.env} has, each name followed by its value
     */
    String[] environment() {
        return JsProcess.environment(variables);
    }
}

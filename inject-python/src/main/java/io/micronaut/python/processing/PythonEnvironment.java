/*
 * Copyright 2017-2025 original authors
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
package io.micronaut.python.processing;

import io.micronaut.core.annotation.Experimental;
import io.micronaut.core.annotation.Internal;
import io.micronaut.python.processing.model.ClassDef;
import io.micronaut.python.processing.model.DecoratorDef;
import io.micronaut.python.processing.model.ScriptDef;
import org.graalvm.polyglot.Context;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Represents a Python environment containing parsed Python classes, decorators, scripts, and the GraalVM Polyglot context.
 * This record holds the state of a Python module after parsing, providing access to class definitions, script definitions, and decorators.
 *
 * @param classes A map of Python class names to their definitions.
 * @param scripts A map of Python script names to their definitions.
 * @param decorators A map of Python decorator names to their definitions.
 * @param shadowedTypes The simple names of the top-level classes per source path that another definition of the same
 *                      generated Java type name replaces, so the package initializers must not import them.
 * @param typeSources The path of the source each generated Java type is built from, keyed by the qualified Java type
 *                    name: the classes, and the modules that generate a Java class of their own. Internal to the
 *                    Python processing, which reports it to incremental compilation as the owner of each type.
 * @param context The GraalVM Polyglot context used for executing Python code.
 * @since 5.2.0
 * @author Micronaut
 */
@Experimental
public record PythonEnvironment(
    Map<String, ClassDef> classes,
    Map<String, ScriptDef> scripts,
    Map<String, DecoratorDef> decorators,
    Map<String, List<String>> shadowedTypes,
    @Internal
    Map<String, String> typeSources,
    Context context
) implements AutoCloseable {

    public PythonEnvironment(
        Map<String, ClassDef> classes,
        Map<String, ScriptDef> scripts,
        Map<String, DecoratorDef> decorators,
        Context context
    ) {
        this(classes, scripts, decorators, Map.of(), Map.of(), context);
    }

    public PythonEnvironment(
        Map<String, ClassDef> classes,
        Map<String, ScriptDef> scripts,
        Map<String, DecoratorDef> decorators,
        Map<String, List<String>> shadowedTypes,
        Context context
    ) {
        this(classes, scripts, decorators, shadowedTypes, Map.of(), context);
    }

    public PythonEnvironment {
        classes = Collections.unmodifiableMap(classes);
        scripts = Collections.unmodifiableMap(scripts.entrySet()
        .stream()
            .filter(entry -> generatesClass(entry.getValue()))
            .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue)));
        decorators = Collections.unmodifiableMap(decorators);
        shadowedTypes = Collections.unmodifiableMap(shadowedTypes);
        typeSources = Collections.unmodifiableMap(typeSources);
    }

    /**
     * Whether a module generates a Java class of its own: it has script functions, typed script attributes or
     * module annotations.
     *
     * @param script The module
     * @return {@code true} when the module has a Java class
     */
    @Internal
    public static boolean generatesClass(ScriptDef script) {
        return !script.functions().isEmpty()
            || !script.attributes().isEmpty()
            || !script.decorators().isEmpty();
    }

    @Override
    public void close() {
        if (context != null) {
            context.close();
        }
    }
}

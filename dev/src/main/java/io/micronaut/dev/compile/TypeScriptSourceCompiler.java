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
package io.micronaut.dev.compile;

import io.micronaut.core.annotation.Experimental;
import io.micronaut.core.reflect.ClassUtils;
import org.jspecify.annotations.Nullable;

import java.util.Set;

/**
 * The embedded TypeScript compiler: the compile tool of {@code micronaut-inject-typescript}, which a build runs for
 * a source set. It has the TypeScript compiler check the sources and emit their JavaScript, and writes the Java
 * types and the bean definitions of the TypeScript types.
 *
 * <p>The TypeScript sources are compiled after the Java sources of the module, against their classes, as a build
 * compiles them: a TypeScript source imports Java types, and a Java source cannot name the Java type written for a
 * TypeScript one. So no language is compiled jointly, and a change of what a Java class declares compiles the
 * TypeScript sources again. They compile into a class output of their own, which no other language writes to.</p>
 *
 * <p>The first compilation of a project compiles all the sources, and one after an edit those that changed and
 * those that depend on what changed of them: the tool keeps its output, and a record of what it was written from,
 * beside the class output. One process of the TypeScript compiler serves the compilations of
 * a session, and the declarations of the Java API are written again only when the classpath changes or the sources
 * import more of Java. What the tool wrote replaces what changed in the class output as one
 * transaction, so a failed edit leaves the running generation intact. Available when
 * {@code micronaut-inject-typescript} is on the launch classpath; the module does not depend on it.</p>
 *
 * @author graemerocher
 * @since 5.4.0
 */
@Experimental
public final class TypeScriptSourceCompiler implements SourceCompiler {

    private static final String COMPILER = "io.micronaut.typescript.tool.TypeScriptCompile";

    @Nullable
    private TypeScriptCompilation compilation;

    @Override
    public Set<SourceKind> kinds() {
        return Set.of(SourceKind.TYPESCRIPT);
    }

    @Override
    public boolean isAvailable() {
        return ClassUtils.isPresent(COMPILER, TypeScriptSourceCompiler.class.getClassLoader());
    }

    @Override
    public synchronized CompilationResult compile(CompilationRequest request) {
        if (!isAvailable()) {
            throw new IllegalStateException("micronaut-inject-typescript is not on the classpath: development mode compiles TypeScript sources with its compile tool");
        }
        TypeScriptCompilation current = compilation;
        if (current == null) {
            // the TypeScript types are referenced by that class alone, so this one loads without them present
            current = new TypeScriptCompilation();
            compilation = current;
        }
        return current.compile(request);
    }

    @Override
    public synchronized void close() {
        TypeScriptCompilation current = compilation;
        compilation = null;
        if (current != null) {
            current.close();
        }
    }
}

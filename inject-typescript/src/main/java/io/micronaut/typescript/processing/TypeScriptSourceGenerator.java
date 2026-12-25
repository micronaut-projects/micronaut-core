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
package io.micronaut.typescript.processing;

import io.micronaut.core.annotation.Internal;
import io.micronaut.inject.visitor.VisitorContext;
import io.micronaut.sourcegen.generator.SourceGenerator;
import io.micronaut.sourcegen.generator.SourceGenerators;
import io.micronaut.sourcegen.model.ObjectDef;

import java.io.IOException;
import java.io.Writer;

/**
 * What writes a class that a visitor generates for a type of the TypeScript sources: the generator of Java sources.
 *
 * <p>A visitor that generates code asks Micronaut Sourcegen for the generator of the language it visits, and
 * generates nothing where there is none. Micronaut Serialization writes its serializers and deserializers so: a
 * type without them is written and read through its introspection, which costs more than twice the time. The
 * types of the TypeScript sources are Java types to everything that reads the class path, and the build compiles
 * the Java sources it writes for them, so what a visitor generates for one is written as a Java source and
 * compiled with them.</p>
 */
@Internal
public final class TypeScriptSourceGenerator implements SourceGenerator {

    @Override
    public VisitorContext.Language getLanguage() {
        return VisitorContext.Language.TYPESCRIPT;
    }

    @Override
    public void write(ObjectDef objectDef, Writer writer) throws IOException {
        // looked up as it is used: the generators are listed while this one is created
        SourceGenerators.findByLanguage(VisitorContext.Language.JAVA)
            .orElseThrow(() -> new IllegalStateException("The Java source generator of Micronaut Sourcegen is not on the processor path"))
            .write(objectDef, writer);
    }
}

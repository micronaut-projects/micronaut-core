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
package io.micronaut.polyglot.processing;

import io.micronaut.core.annotation.Experimental;
import io.micronaut.core.annotation.Internal;
import io.micronaut.inject.visitor.VisitorContext;
import io.micronaut.sourcegen.generator.SourceGenerator;
import io.micronaut.sourcegen.generator.SourceGenerators;
import io.micronaut.sourcegen.model.ClassTypeDef;
import io.micronaut.sourcegen.model.ObjectDef;

import java.io.IOException;
import java.io.StringWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Names Java types in the Java sources Sourcegen writes, whatever their packages and classes are called.
 *
 * <p>Sourcegen is given the name of a type and tells the package from the class by the case of the letters: a package
 * named {@code _types} or a class named {@code point} is none it can tell, and it fails. Such a type is given to it
 * under a name that stands for the type, which {@link #generator()} replaces by the name of the type in what
 * Sourcegen wrote. Any other type is given to it as it is.</p>
 *
 * @since 5.4.0
 */
@Internal
@Experimental
public final class JavaTypeNames {

    private static final String PACKAGE = "io.micronaut.polyglot.names";
    private static final String STAND_IN = "JavaTypeNamed0x";
    private static final Pattern IMPORT = Pattern.compile("(?m)^import " + Pattern.quote(PACKAGE + '.' + STAND_IN) + "[0-9a-f]+;\\R");
    // a literal is matched first, so that what it holds is left as it is
    private static final Pattern NAMED = Pattern.compile("\"[^\"\\\\\\n]*+(?:\\\\.[^\"\\\\\\n]*+)*+\"|'(?:[^'\\\\]|\\\\.)'|(?:" + Pattern.quote(PACKAGE + '.') + ")?\\b" + STAND_IN + "((?:[0-9a-f]{2})+)\\b");

    private JavaTypeNames() {
    }

    /**
     * @param name The name of a class, where a nested one is separated by a dollar sign or a dot
     * @return The type that Sourcegen is given for it, in a source that {@link #generator()} writes
     */
    public static ClassTypeDef of(String name) {
        return ofSource(canonical(name));
    }

    /**
     * @param name The name that Java source refers to a class by, see {@link JavaSignatures#javaTypeName}: a dollar
     *     sign is part of the name, as it is of a type that is generated for a nested class of a guest language
     * @return The type that Sourcegen is given for it, in a source that {@link #generator()} writes
     */
    public static ClassTypeDef ofSource(String name) {
        return ClassTypeDef.of(isPlain(name) ? name
            : PACKAGE + '.' + STAND_IN + HexFormat.of().formatHex(name.getBytes(StandardCharsets.UTF_8)));
    }

    // The name as Java source has it, where a dot separates a nested class. A dollar sign at an end of a name or beside
    // another separates nothing: such a name is left as it is.
    private static String canonical(String name) {
        String canonical = name.replace('$', '.');
        return canonical.endsWith(".") || canonical.contains("..") ? name : canonical;
    }

    /**
     * @param name The name of a class
     * @return Whether Sourcegen can tell the package from the class
     */
    static boolean isPlain(String name) {
        String canonical = canonical(name);
        int start = 0;
        while (start < canonical.length() && Character.isLowerCase(canonical.codePointAt(start))) {
            int dot = canonical.indexOf('.', start);
            if (dot < 0) {
                return false;
            }
            start = dot + 1;
        }
        for (String simpleName : canonical.substring(start).split("\\.", -1)) {
            if (simpleName.isEmpty() || !Character.isUpperCase(simpleName.codePointAt(0))) {
                return false;
            }
        }
        return true;
    }

    /**
     * @return The generator of Java sources, for definitions that name types by {@link #of(String)}, or empty where
     *     there is none on the processor path
     */
    public static Optional<SourceGenerator> generator() {
        return SourceGenerators.findByLanguage(VisitorContext.Language.JAVA).map(NamingGenerator::new);
    }

    // The source with the names of the types in place of what stands for them, each in full, so that no import
    // is needed
    static String named(String source) {
        if (!source.contains(STAND_IN)) {
            return source;
        }
        return NAMED.matcher(IMPORT.matcher(source).replaceAll(""))
            .replaceAll(found -> Matcher.quoteReplacement(found.group(1) == null ? found.group()
                : new String(HexFormat.of().parseHex(found.group(1)), StandardCharsets.UTF_8)));
    }

    private record NamingGenerator(SourceGenerator generator) implements SourceGenerator {

        @Override
        public VisitorContext.Language getLanguage() {
            return generator.getLanguage();
        }

        @Override
        public void write(ObjectDef objectDef, Writer writer) throws IOException {
            StringWriter source = new StringWriter();
            generator.write(objectDef, source);
            writer.write(named(source.toString()));
        }
    }
}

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

import io.micronaut.core.annotation.Experimental;
import io.micronaut.typescript.compiler.TypeScriptModel.Module;

import java.util.Map;
import java.util.Set;

/**
 * What a compilation that compiles some of the sources tells the processor of all of them. The processor writes the
 * Java types and the bean definitions of the sources being compiled alone. What it writes from every source, such as
 * the list of what the modules import from Java, it writes from these: the sources being compiled as they are now,
 * and the others as the compilation that last compiled them left them.
 *
 * @param sources Every source of the compilation by its path below the source directory, in the order a compilation
 *     of all of them has them. The model of a source being compiled is the one of the result the processor is given,
 *     and that of another is the one that was kept of it, which the result has among the sources compiled before.
 * @param kept What is known of the sources that are not compiled now, by the same path. Where the sources being
 *     compiled are compiled for their modules alone, what is known of those too.
 * @param modulesOnly Whether the sources being compiled declare what they declared before, so that their Java types
 *     and bean definitions are the ones the class path has, and their modules alone are written again
 * @param everyClass Whether the visitors see the classes of every source also where none of them aggregates: a
 *     visitor wrote a file before that is named after no source, so only what the visitors write for all the
 *     classes says whether it is still written
 * @param library The Java types that were written for types of the sources compiled before, which a signature of
 *     these sources was the first to name: the qualified name of the type each was written for, by the name of the
 *     Java type. A type has its own Java type, and where it is data a mapping beside it.
 *
 * @since 5.4.0
 */
@Experimental
public record TypeScriptIncrement(Map<String, Module> sources, Map<String, Facts> kept, boolean modulesOnly, boolean everyClass, Map<String, String> library) {

    /**
     * What a compilation leaves of a source for the ones that do not compile it again.
     *
     * @param stubs The names of the Java types written for it: those of its types, their mappings, and the test class
     *     of a test file
     * @param viewed The Java types its classes are given a view of
     * @param imports What its module imports from Java, as {@link TypeScriptBeanDefinitionProcessor} reads it from
     *     the emitted JavaScript
     * @param members The names of the members its module reads
     */
    public record Facts(Set<String> stubs, Set<String> viewed, Set<String> imports, Set<String> members) {

        /**
         * Nothing.
         */
        public static final Facts NONE = new Facts(Set.of(), Set.of(), Set.of(), Set.of());
    }

    /**
     * What the processor says of a compilation once it ran.
     *
     * @param facts What it leaves of each source it compiled, by the path of the source
     * @param owners The path of the source each Java type was written for, by the name of the type: the types of
     *     {@link Facts#stubs()}, the classes a source imports with {@code @ClassImport}, and the types whose Java
     *     source a visitor wrote for the classes of that source alone
     * @param aggregates What was written from every source, each by what it is: {@code imports}, {@code tests} and
     *     {@code native} with the path of the file below the class output, and {@code functions} with the name of
     *     the class. One that is not named was not written.
     * @param visited The files the visitors wrote, and those of the beans they registered, by their path below the
     *     class output
     * @param visitedTypes The names of the Java types whose source a visitor wrote for the classes of several sources,
     *     or without saying for which classes
     * @param visitedAll Whether the visitors saw the classes of every source, so that what they wrote from all the
     *     classes they saw is whole
     * @param library The Java types the output has for types of the sources compiled before, as
     *     {@link TypeScriptIncrement#library()} has them: those written now, and of those written earlier the ones
     *     whose type a signature of these sources still names
     */
    public record Outcome(Map<String, Facts> facts, Map<String, String> owners, Map<String, String> aggregates, Set<String> visited, Set<String> visitedTypes,
                          boolean visitedAll, Map<String, String> library) {
    }
}

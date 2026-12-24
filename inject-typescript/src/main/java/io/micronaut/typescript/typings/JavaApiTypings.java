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
package io.micronaut.typescript.typings;

import io.micronaut.core.annotation.Experimental;

import java.io.IOException;
import java.io.InputStream;
import java.lang.classfile.ClassModel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Writes TypeScript declarations for the public Java API on a class path, read from the class files.
 *
 * <p>Every Java package becomes one ambient module named {@code java:} and the package, so that
 * {@code import { HttpResponse } from "java:io.micronaut.http"} type-checks and completes in an editor. The
 * declarations describe what GraalJS hands to JavaScript for a host object, which is why a Java enum is a class with
 * constants and a record has accessor methods. The types of the JDK that an application meets at the boundary, such
 * as lists, maps and futures, are declared by a small hand-written module, {@value #HELPER_MODULE}.</p>
 *
 * <p>A parameter that is a functional interface also takes a function, as GraalJS does. Where GraalJS would give the
 * function to another overload, the declaration does not offer it: for a function, GraalJS prefers an overload that
 * takes a map, then one that takes {@code java.util.function.Function}, and refuses to choose between any other two
 * functional interfaces. An overload that is only reachable with a function GraalJS would misdirect is left out, so
 * that the compiler refuses the call that would fail when it runs.</p>
 *
 * <p>An annotation is declared in two forms, as it is for Python: called with its members,
 * {@code @Controller("/books")}, and, where no member is required, applied as it is, {@code @Singleton}.</p>
 *
 * @since 5.4.0
 */
@Experimental
public final class JavaApiTypings {

    /**
     * The module that declares the numeric aliases and the JDK types the generated declarations refer to.
     */
    public static final String HELPER_MODULE = "micronaut";

    /** The name of the type, declared beside a Java interface, that holds only the methods a class has to write. */
    public static final String REQUIRED = "Required";

    /**
     * The name of that type beside a Java interface that has a nested type of its own named {@code Required}.
     */
    public static final String REQUIRED_RENAMED = REQUIRED + "$";

    private static final String STREAMS = "import(\"java:java.util.stream\")";

    private JavaApiTypings() {
    }

    /**
     * Reads the Java packages that sources import, in any form: {@code import { LoggerFactory } from "java:org.slf4j"},
     * {@code import type}, {@code import * as}, {@code export ... from} and {@code import("java:...")}. A build declares
     * them whether or not it names them.
     *
     * @param sources The text of the TypeScript sources
     * @return The names of the packages
     */
    public static Set<String> importedPackages(Collection<String> sources) {
        return JavaClasspathScanner.importedPackages(sources);
    }

    /**
     * Reads the class files of the types of the JDK that sources import. The JDK is no class path that can be
     * listed, and it is too large to declare whole, so a build declares of it what its sources name:
     * {@code import { MessageDigest } from "java:java.security"}.
     *
     * @param sources The text of the TypeScript sources
     * @param always The names of types to read whatever the sources import
     * @return The class files that were found, by the name of the type. A name that is no type of the JDK is left
     *     out, and the compiler then reports the import.
     * @throws IOException If a class file cannot be read
     */
    public static Map<String, byte[]> jdkTypes(Collection<String> sources, Collection<String> always) throws IOException {
        return JavaClasspathScanner.jdkTypes(sources, always);
    }

    /**
     * Generates the declarations of the public types in the selected packages.
     *
     * @param classpath Directories of class files and jars
     * @param packages Selects the Java packages to declare
     * @param documentation The documentation of members by type name, see {@link JavadocReader}; empty for none
     * @return The declaration files
     * @throws IOException If a class path entry cannot be read
     */
    public static Result generate(List<Path> classpath, Predicate<String> packages, Map<String, Map<String, String>> documentation) throws IOException {
        return generate(classpath, List.of(), packages, documentation);
    }

    /**
     * Generates the declarations of the public types in the selected packages, and of single classes that are not
     * on a class path that can be listed, such as those of the JDK.
     *
     * @param classpath Directories of class files and jars
     * @param classFiles The class files of further types to declare, if their package is selected
     * @param packages Selects the Java packages to declare
     * @param documentation The documentation of members by type name, see {@link JavadocReader}; empty for none
     * @return The declaration files
     * @throws IOException If a class path entry cannot be read
     */
    public static Result generate(List<Path> classpath, List<byte[]> classFiles, Predicate<String> packages,
                                  Map<String, Map<String, String>> documentation) throws IOException {
        return generate(classpath, classFiles, packages, Set.of(), documentation);
    }

    /**
     * Generates the declarations of the public types in the selected packages, and in those that sources import. A
     * package named {@code impl} or {@code internal}, or one below it, is declared only where a source imports from it.
     *
     * @param classpath Directories of class files and jars
     * @param classFiles The class files of further types to declare, if their package is selected
     * @param packages Selects the Java packages to declare
     * @param imported The packages that sources import, see {@link #importedPackages(Collection)}
     * @param documentation The documentation of members by type name, see {@link JavadocReader}; empty for none
     * @return The declaration files
     * @throws IOException If a class path entry cannot be read
     */
    public static Result generate(List<Path> classpath, List<byte[]> classFiles, Predicate<String> packages, Set<String> imported,
                                  Map<String, Map<String, String>> documentation) throws IOException {
        Map<String, ClassModel> classes = JavaClasspathScanner.scan(classpath, classFiles, packages, imported);
        JavaApiModel model = new JavaApiModel(classes, documentation);
        return JavaModuleWriter.writeAll(model);
    }

    /**
     * Writes the declarations of {@code micronaut/test}, the module a test written against Vitest asks the
     * application through. They refer to the declarations of {@code vitest}, so they are written only for a project
     * that has the package: elsewhere the compiler would report that it cannot find it.
     *
     * @param directory The directory, typically {@code .micronaut/types}
     * @throws IOException If the file cannot be written
     */
    public static void writeTestModule(Path directory) throws IOException {
        Files.createDirectories(directory);
        writeModule(directory, "micronaut-test.d.ts", true);
    }

    private static void writeModule(Path directory, String module, boolean streams) throws IOException {
        try (InputStream helper = JavaApiTypings.class.getResourceAsStream(module)) {
            if (helper == null) {
                throw new IOException("The helper module " + module + " is missing");
            }
            String text = new String(helper.readAllBytes(), StandardCharsets.UTF_8);
            // a collection has a stream where the type of one is declared
            NodeTypings.write(directory.resolve(module), (streams ? text : text.lines().filter(line -> !line.contains(STREAMS)).collect(Collectors.joining("\n", "", "\n"))).getBytes(StandardCharsets.UTF_8));
        }
    }

    /**
     * The generated files and what they contain.
     *
     * @param files The declaration files by path, relative to the directory they are written to
     * @param packageCount The number of ambient modules
     * @param typeCount The number of Java types declared
     * @param memberCount The number of constructors, methods and fields declared
     * @param overloadsLeftOut The overloads that are not declared, because GraalJS gives a function to another one
     * @param overloadsNarrowed The overloads that are declared without the function they would otherwise take
     * @param functions The functional interfaces a parameter is declared to take a function for, by binary name.
     *     The run time hands a function to each of them as an object that calls it on its event loop.
     */
    public record Result(Map<String, String> files, int packageCount, int typeCount, int memberCount,
                         List<String> overloadsLeftOut, List<String> overloadsNarrowed, Map<String, FunctionType> functions) {

        /**
         * Writes the files, and the helper module beside them.
         *
         * @param directory The directory, typically {@code .micronaut/types}
         * @throws IOException If a file cannot be written
         */
        public void writeTo(Path directory) throws IOException {
            for (Map.Entry<String, String> file : files.entrySet()) {
                Path target = directory.resolve(file.getKey());
                Files.createDirectories(target.getParent());
                Files.writeString(target, file.getValue());
            }
            // a package that is no longer declared, an import of which has to be refused, left by a compilation before
            Path declared = directory.resolve("java");
            if (Files.isDirectory(declared)) {
                try (Stream<Path> present = Files.list(declared)) {
                    for (Path file : (Iterable<Path>) present.filter(f -> f.toString().endsWith(".d.ts"))::iterator) {
                        if (!files.containsKey("java/" + file.getFileName())) {
                            Files.delete(file);
                        }
                    }
                }
            }
            String streams = files.get("java/java.util.stream.d.ts");
            writeModule(directory, "micronaut.d.ts", streams != null && streams.contains("class Stream<"));
        }

        /**
         * @return The size of the generated declarations in characters
         */
        public long size() {
            return files.values().stream().mapToLong(String::length).sum();
        }
    }

    /**
     * What the run time is told of a functional interface.
     *
     * @param parameters The number of parameters of its method, by which a function is given to one of two
     *     overloads that take functions
     */
    public record FunctionType(int parameters) {
    }
}

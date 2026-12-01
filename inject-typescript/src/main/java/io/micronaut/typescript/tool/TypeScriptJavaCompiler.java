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
package io.micronaut.typescript.tool;

import io.micronaut.core.annotation.Internal;
import io.micronaut.typescript.compiler.TypeScriptCompiler;
import io.micronaut.typescript.processing.TypeScriptBeanDefinitionProcessor;
import io.micronaut.typescript.processing.TypeScriptIncrement;
import io.micronaut.typescript.typings.JavaApiTypings;
import org.jspecify.annotations.Nullable;

import javax.annotation.processing.Processor;
import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;
import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.CodeSource;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Consumer;
import java.util.stream.Stream;

/**
 * Invokes {@code javac} with Micronaut's annotation processors and {@link DirectOutput} wiring,
 * formats compiler diagnostics, and fingerprints the JDK and processor/visitor containers.
 */
@Internal
final class TypeScriptJavaCompiler {

    // the code the Java compiler gives a warning that a processor printed
    private static final String PROCESSOR_WARNING = "compiler.warn.proc.messager";
    // The Java compiler needs a source to start on: the Java types of the TypeScript ones are written while it runs
    private static final String TRIGGER_PACKAGE = "micronaut_typescript_build";
    private static final String TRIGGER = "Sources";
    // what names the processors, the visitors and what changes the annotations they read, in what loads them
    private static final List<String> SERVICES = List.of(
        "META-INF/services/javax.annotation.processing.Processor",
        "META-INF/services/io.micronaut.inject.visitor.TypeElementVisitor",
        "META-INF/micronaut/io.micronaut.inject.visitor.TypeElementVisitor",
        "META-INF/services/io.micronaut.inject.visitor.PackageElementVisitor",
        "META-INF/micronaut/io.micronaut.inject.visitor.PackageElementVisitor",
        "META-INF/services/io.micronaut.inject.annotation.AnnotationMapper",
        "META-INF/micronaut/io.micronaut.inject.annotation.AnnotationMapper",
        "META-INF/services/io.micronaut.inject.annotation.AnnotationTransformer",
        "META-INF/micronaut/io.micronaut.inject.annotation.AnnotationTransformer",
        "META-INF/services/io.micronaut.inject.annotation.AnnotationRemapper",
        "META-INF/micronaut/io.micronaut.inject.annotation.AnnotationRemapper"
    );

    private TypeScriptJavaCompiler() {
    }

    // Runs the Java compiler on nothing but a source to start on, with the processors of the class path and the one
    // that writes the Java types of the TypeScript sources.
    // The outcome is null where the sources did not compile. Where some of the sources are compiled, the processor
    // is told of all of them.
    static TypeScriptIncrement.@Nullable Outcome compile(TypeScriptCompiler.Result compiled, Map<String, JavaApiTypings.FunctionType> functionTypes,
                                                         List<String> options, Path work, Consumer<String> messages, Path into, List<Path> against,
                                                         @Nullable TypeScriptIncrement increment) throws IOException {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler == null) {
            messages.accept("The TypeScript sources are compiled with the Java compiler, which this Java runtime does not have");
            return null;
        }
        Files.createDirectories(into);
        // the Java sources of the generated types are kept beside the other work, out of what is packaged
        Path generated = Files.createDirectories(work.resolve("java"));
        List<Processor> processors = new ArrayList<>();
        TypeScriptBeanDefinitionProcessor processor = new TypeScriptBeanDefinitionProcessor(compiled, null).functionTypes(functionTypes).output(into);
        if (increment == null || !increment.modulesOnly()) {
            // those of Micronaut's annotation processing write their class files to the output themselves, see DirectOutput
            Set<Path> created = new HashSet<>();
            // the module has no module-info: it is loaded from the class path, where no service is declared
            //noinspection Java9UndeclaredServiceUsage
            ServiceLoader.load(Processor.class, TypeScriptCompile.class.getClassLoader()).stream()
                .forEach(found -> processors.add(DirectOutput.of(found.get(), found.type().getName(), into, created)));
        }
        if (increment != null) {
            processor.increment(increment);
        }
        processors.add(processor);
        List<String> arguments = new ArrayList<>(List.of("-d", into.toString(), "-s", generated.toString(), "-parameters"));
        if (!against.isEmpty()) {
            arguments.add("-classpath");
            arguments.add(String.join(File.pathSeparator, against.stream().map(Path::toString).toList()));
        }
        arguments.addAll(options);
        DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<>();
        boolean compiledJava;
        try (StandardJavaFileManager files = compiler.getStandardFileManager(diagnostics, Locale.ENGLISH, StandardCharsets.UTF_8)) {
            JavaCompiler.CompilationTask task = compiler.getTask(null, files, diagnostics, arguments, null, List.of(new Trigger()));
            task.setProcessors(processors);
            compiledJava = task.call();
        }
        reportDiagnostics(diagnostics, messages);
        deleteTriggerClass(into);
        return compiledJava ? processor.getOutcome() : null;
    }

    private static void reportDiagnostics(DiagnosticCollector<JavaFileObject> diagnostics, Consumer<String> messages) {
        for (Diagnostic<? extends JavaFileObject> diagnostic : diagnostics.getDiagnostics()) {
            // A warning is said where a processor reports it: about the sources, which their author can change.
            // What the Java compiler itself warns of is about the Java types the build writes, and is not said.
            if (diagnostic.getKind() == Diagnostic.Kind.ERROR || diagnostic.getKind() == Diagnostic.Kind.MANDATORY_WARNING
                || diagnostic.getKind() == Diagnostic.Kind.WARNING && PROCESSOR_WARNING.equals(diagnostic.getCode())) {
                messages.accept(diagnostic.getKind().name().toLowerCase(Locale.ENGLISH) + ": " + diagnostic.getMessage(Locale.ENGLISH));
            }
        }
    }

    // the class of the source the compiler started on is not part of what was compiled
    private static void deleteTriggerClass(Path into) throws IOException {
        Path trigger = into.resolve(TRIGGER_PACKAGE);
        Files.deleteIfExists(trigger.resolve(TRIGGER + ".class"));
        try (Stream<Path> left = Files.isDirectory(trigger) ? Files.list(trigger) : Stream.empty()) {
            if (left.findAny().isEmpty()) {
                Files.deleteIfExists(trigger);
            }
        }
    }

    /**
     * A message of the compiler names a source by its path in the project of the work directory, where the sources
     * are copied: relative to the project, or absolute. A reader and an editor want the file of the source directory
     * it was copied from, so that is what the message names where one of the directories has it.
     *
     * @param message The message
     * @param project The project in the work directory
     * @param sourceDirectories The directories of the sources
     * @return The message, naming the file of a source directory
     */
    static String located(String message, Path project, List<Path> sourceDirectories) {
        Path sourceRoot = project.resolve(TypeScriptCompiler.SOURCE_DIRECTORY);
        // the compiler names a file with slashes, and a message of the build with the separator of the system
        String slashed = sourceRoot.toString().replace(File.separatorChar, '/') + "/";
        for (String prefix : List.of(sourceRoot + File.separator, slashed, TypeScriptCompiler.SOURCE_DIRECTORY + "/")) {
            if (!message.startsWith(prefix)) {
                continue;
            }
            int end = prefix.length();
            while (end < message.length() && message.charAt(end) != '(' && message.charAt(end) != ':') {
                end++;
            }
            String relative = message.substring(prefix.length(), end);
            for (Path directory : sourceDirectories) {
                Path file = directory.resolve(relative);
                if (Files.isRegularFile(file)) {
                    return file.toAbsolutePath().normalize() + message.substring(end);
                }
            }
        }
        return message;
    }

    // What compiles the sources: the jars of the class path of the JVM, each by its size and time, and what the
    // processors and the visitors are loaded from, wherever that is. A build runs the tool with the compiler and
    // the processors on the class path of the JVM, a development mode loads them as it sees fit, and a build of
    // several projects has them in directories of classes: another release of any of them writes another output.
    // And the JDK the tool runs on, by its version: the declarations of the types of the JDK are written from its
    // classes, so those another JDK wrote are not the ones this one would write.
    static String tools() {
        StringBuilder tools = new StringBuilder();
        tools.append("jdk ").append(Runtime.version()).append(' ').append(System.getProperty("java.vendor", "")).append('\n');
        Set<Path> stamped = new HashSet<>();
        for (String entry : TypeScriptCompileArgs.entries(System.getProperty("java.class.path", ""), File.pathSeparator)) {
            try {
                Path file = Path.of(entry).toAbsolutePath().normalize();
                if (Files.isRegularFile(file) && stamped.add(file)) {
                    stampFile(file, entry, tools);
                }
            } catch (RuntimeException e) {
                tools.append(entry).append('\n');
            }
        }
        for (Path container : containers(TypeScriptCompile.class.getClassLoader())) {
            if (stamped.add(container)) {
                tools.append(stamp(container));
            }
        }
        return tools.toString();
    }

    /**
     * @param loader What loads the processors and the visitors
     * @return The jars and the directories it loads them from, and the one this tool is loaded from
     */
    static Set<Path> containers(@Nullable ClassLoader loader) {
        Set<Path> containers = new TreeSet<>();
        try {
            CodeSource source = TypeScriptCompile.class.getProtectionDomain().getCodeSource();
            if (source != null && source.getLocation() != null && "file".equals(source.getLocation().getProtocol())) {
                containers.add(Path.of(source.getLocation().toURI()).toAbsolutePath().normalize());
            }
            if (loader != null) {
                for (String service : SERVICES) {
                    for (URL found : Collections.list(loader.getResources(service))) {
                        Path container = container(found, service);
                        if (container != null) {
                            containers.add(container);
                        }
                    }
                }
            }
        } catch (IOException | URISyntaxException | RuntimeException e) {
            // what cannot be asked is not told apart
        }
        return containers;
    }

    // The jar or the directory a resource is in, or null where it is in neither
    private static @Nullable Path container(URL resource, String name) throws URISyntaxException {
        String address = resource.toString();
        if (address.startsWith("jar:file:")) {
            int end = address.indexOf("!/");
            return end < 0 ? null : Path.of(new URI(address.substring("jar:".length(), end))).toAbsolutePath().normalize();
        }
        if (!address.startsWith("file:")) {
            return null;
        }
        Path file = Path.of(resource.toURI()).toAbsolutePath().normalize();
        for (int i = name.split("/").length; i > 0 && file != null; i--) {
            file = file.getParent();
        }
        return file;
    }

    /**
     * @param container A jar or a directory of classes
     * @return What tells it from another release of itself: the size and time of the jar, or of every file of the
     *     directory
     */
    static String stamp(Path container) {
        StringBuilder stamps = new StringBuilder();
        if (Files.isDirectory(container)) {
            try (Stream<Path> files = Files.walk(container)) {
                for (Path file : files.sorted().toList()) {
                    stampFile(file, file.toString(), stamps);
                }
            } catch (IOException | RuntimeException e) {
                stamps.append(container).append(' ').append(e).append('\n');
            }
        } else {
            stampFile(container, container.toString(), stamps);
        }
        return stamps.toString();
    }

    // A file by its size and time, where it is one
    static void stampFile(Path file, String name, StringBuilder stamps) {
        try {
            BasicFileAttributes attributes = Files.readAttributes(file, BasicFileAttributes.class);
            if (attributes.isRegularFile()) {
                stamps.append(name).append(' ').append(attributes.size()).append(' ').append(attributes.lastModifiedTime().toMillis()).append('\n');
            }
        } catch (IOException | RuntimeException e) {
            // no such file: nothing to tell an installation by
        }
    }

    // The one Java source of a compilation
    private static final class Trigger extends SimpleJavaFileObject {

        Trigger() {
            super(URI.create("string:///" + TRIGGER_PACKAGE + "/" + TRIGGER + ".java"), Kind.SOURCE);
        }

        @Override
        public CharSequence getCharContent(boolean ignoreEncodingErrors) {
            return "package " + TRIGGER_PACKAGE + "; final class " + TRIGGER + " { }";
        }
    }
}

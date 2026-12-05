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

import javax.annotation.processing.Completion;
import javax.annotation.processing.Filer;
import javax.annotation.processing.FilerException;
import javax.annotation.processing.Messager;
import javax.annotation.processing.ProcessingEnvironment;
import javax.annotation.processing.Processor;
import javax.annotation.processing.RoundEnvironment;
import javax.lang.model.SourceVersion;
import javax.lang.model.element.AnnotationMirror;
import javax.lang.model.element.Element;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.TypeElement;
import javax.lang.model.util.Elements;
import javax.lang.model.util.Types;
import javax.tools.FileObject;
import javax.tools.JavaFileManager;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.StandardLocation;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Has the processors of Micronaut write their class files and resources to the class output as files, and not hand
 * them to the Java compiler.
 *
 * <p>For every class file it is handed, the compiler looks the name up on the whole class path, in every module of
 * the JDK, to say whether the type exists already; for every file, it goes through the files handed to it before; and
 * a round that handed it a class file is followed by another, in which every source generated so far is entered
 * again. The class files these processors write are bean definitions, which no source names, so the compiler has no
 * use for them: of several hundred TypeScript sources that is a tenth of the compilation. A source file is still
 * handed to the compiler, which compiles it.</p>
 *
 * <p>The processors that write so are the ones of Micronaut's own annotation processing, which are named here: they
 * take no class they generated for a class to process in a later round, so the round the compiler leaves out is one
 * they do nothing in. Any other processor is given the compiler's own environment: it may depend on what the
 * compiler does with what it is handed, on the round that follows, or on the compiler itself.</p>
 *
 * <p>What the compiler refuses is refused here too: a class or a resource that is created a second time in one
 * compilation, a resource that is read after it was created, and a name that leaves the class output.</p>
 */
@Internal
final class DirectOutput {

    // the processors of micronaut-inject-java
    private static final Set<String> PROCESSORS = Set.of(
        "io.micronaut.annotation.processing.TypeElementVisitorProcessor",
        "io.micronaut.annotation.processing.AggregatingTypeElementVisitorProcessor",
        "io.micronaut.annotation.processing.PackageElementVisitorProcessor",
        "io.micronaut.annotation.processing.AggregatingPackageElementVisitorProcessor",
        "io.micronaut.annotation.processing.BeanDefinitionInjectProcessor",
        "io.micronaut.annotation.processing.MixinVisitorProcessor"
    );

    private DirectOutput() {
    }

    /**
     * @param processor A processor
     * @param name The name of its class
     * @param output The class output of the compilation
     * @param created The files the processors of the compilation created so far, which this one adds to
     * @return The processor, writing to the class output itself where it is one of those named here
     */
    static Processor of(Processor processor, String name, Path output, Set<Path> created) {
        return PROCESSORS.contains(name) ? new Direct(processor, output, created) : processor;
    }

    private record Direct(Processor processor, Path output, Set<Path> created) implements Processor {

        @Override
        public Set<String> getSupportedOptions() {
            return processor.getSupportedOptions();
        }

        @Override
        public Set<String> getSupportedAnnotationTypes() {
            return processor.getSupportedAnnotationTypes();
        }

        @Override
        public SourceVersion getSupportedSourceVersion() {
            return processor.getSupportedSourceVersion();
        }

        @Override
        public void init(ProcessingEnvironment environment) {
            processor.init(new Environment(environment, new DirectFiler(environment.getFiler(), output, created)));
        }

        @Override
        public boolean process(Set<? extends TypeElement> annotations, RoundEnvironment round) {
            return processor.process(annotations, round);
        }

        @Override
        public Iterable<? extends Completion> getCompletions(Element element, AnnotationMirror annotation, ExecutableElement member, String userText) {
            return processor.getCompletions(element, annotation, member, userText);
        }
    }

    private record Environment(ProcessingEnvironment environment, Filer filer) implements ProcessingEnvironment {

        @Override
        public Map<String, String> getOptions() {
            return environment.getOptions();
        }

        @Override
        public Messager getMessager() {
            return environment.getMessager();
        }

        @Override
        public Filer getFiler() {
            return filer;
        }

        @Override
        public Elements getElementUtils() {
            return environment.getElementUtils();
        }

        @Override
        public Types getTypeUtils() {
            return environment.getTypeUtils();
        }

        @Override
        public SourceVersion getSourceVersion() {
            return environment.getSourceVersion();
        }

        @Override
        public Locale getLocale() {
            return environment.getLocale();
        }

        @Override
        public boolean isPreviewEnabled() {
            return environment.isPreviewEnabled();
        }
    }

    private static final class DirectFiler implements Filer {
        private final Filer filer;
        private final Path output;
        private final Set<Path> created;
        private final Set<Path> directories = new HashSet<>();

        DirectFiler(Filer filer, Path output, Set<Path> created) {
            this.filer = filer;
            this.output = output.toAbsolutePath().normalize();
            this.created = created;
        }

        @Override
        public JavaFileObject createSourceFile(CharSequence name, Element... originatingElements) throws IOException {
            return filer.createSourceFile(name, originatingElements);
        }

        @Override
        public JavaFileObject createClassFile(CharSequence name, Element... originatingElements) throws IOException {
            Path file = file(name.toString().replace('.', '/') + ".class");
            if (!created.add(file)) {
                throw new FilerException("Attempt to recreate a file for type " + name);
            }
            return new Written(file, JavaFileObject.Kind.CLASS);
        }

        @Override
        public FileObject createResource(JavaFileManager.Location location, CharSequence moduleAndPackage, CharSequence relativeName, Element... originatingElements) throws IOException {
            if (location != StandardLocation.CLASS_OUTPUT) {
                return filer.createResource(location, moduleAndPackage, relativeName, originatingElements);
            }
            Path file = file(path(moduleAndPackage, relativeName));
            if (!created.add(file)) {
                throw new FilerException("Attempt to reopen a file for path " + file);
            }
            return new Written(file, JavaFileObject.Kind.OTHER);
        }

        @Override
        public FileObject getResource(JavaFileManager.Location location, CharSequence moduleAndPackage, CharSequence relativeName) throws IOException {
            if (location == StandardLocation.CLASS_OUTPUT) {
                Path file = inOutput(path(moduleAndPackage, relativeName));
                if (created.contains(file)) {
                    // as the compiler has it: what a compilation writes is not read in it
                    throw new FilerException("Attempt to reopen a file for path " + file);
                }
                if (Files.isRegularFile(file)) {
                    return new Written(file, JavaFileObject.Kind.OTHER);
                }
            }
            return filer.getResource(location, moduleAndPackage, relativeName);
        }

        private static String path(CharSequence moduleAndPackage, CharSequence relativeName) {
            String named = moduleAndPackage.toString();
            // a package may be given with its module before a slash
            String packageName = named.substring(named.indexOf('/') + 1);
            return packageName.isEmpty() ? relativeName.toString() : packageName.replace('.', '/') + "/" + relativeName;
        }

        // The file of a name, which is one of the class output
        private Path inOutput(String path) {
            Path file = output.resolve(path).normalize();
            if (!file.startsWith(output) || file.equals(output)) {
                throw new IllegalArgumentException("Not a name of the class output: " + path);
            }
            return file;
        }

        private Path file(String path) throws IOException {
            Path file = inOutput(path);
            Path parent = file.getParent();
            if (parent != null && directories.add(parent)) {
                Files.createDirectories(parent);
            }
            return file;
        }
    }

    // A file of the class output
    private static final class Written extends SimpleJavaFileObject {
        private final Path file;

        Written(Path file, Kind kind) {
            super(file.toUri(), kind);
            this.file = file;
        }

        @Override
        public OutputStream openOutputStream() throws IOException {
            return new BufferedOutputStream(Files.newOutputStream(file));
        }

        @Override
        public InputStream openInputStream() throws IOException {
            return Files.newInputStream(file);
        }

        @Override
        public CharSequence getCharContent(boolean ignoreEncodingErrors) throws IOException {
            return Files.readString(file);
        }

        @Override
        public long getLastModified() {
            try {
                return Files.getLastModifiedTime(file).toMillis();
            } catch (IOException e) {
                return 0;
            }
        }

        @Override
        public boolean delete() {
            try {
                return Files.deleteIfExists(file);
            } catch (IOException e) {
                return false;
            }
        }
    }
}

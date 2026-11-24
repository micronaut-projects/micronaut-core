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
 * <p>A processor that is not Micronaut's is given the compiler's own environment: it may depend on what the compiler
 * does with what it is handed, or on the compiler itself.</p>
 */
@Internal
final class DirectOutput {

    private DirectOutput() {
    }

    /**
     * @param processor A processor
     * @param name The name of its class
     * @param output The class output of the compilation
     * @return The processor, writing to the class output itself where it is one of Micronaut
     */
    static Processor of(Processor processor, String name, Path output) {
        return name.startsWith("io.micronaut.") ? new Direct(processor, output) : processor;
    }

    private record Direct(Processor processor, Path output) implements Processor {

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
            processor.init(new Environment(environment, new DirectFiler(environment.getFiler(), output)));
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
        private final Set<Path> directories = new HashSet<>();

        DirectFiler(Filer filer, Path output) {
            this.filer = filer;
            this.output = output;
        }

        @Override
        public JavaFileObject createSourceFile(CharSequence name, Element... originatingElements) throws IOException {
            return filer.createSourceFile(name, originatingElements);
        }

        @Override
        public JavaFileObject createClassFile(CharSequence name, Element... originatingElements) throws IOException {
            return new Written(file(name.toString().replace('.', '/') + ".class"), JavaFileObject.Kind.CLASS);
        }

        @Override
        public FileObject createResource(JavaFileManager.Location location, CharSequence moduleAndPackage, CharSequence relativeName, Element... originatingElements) throws IOException {
            if (location != StandardLocation.CLASS_OUTPUT) {
                return filer.createResource(location, moduleAndPackage, relativeName, originatingElements);
            }
            return new Written(file(path(moduleAndPackage, relativeName)), JavaFileObject.Kind.OTHER);
        }

        @Override
        public FileObject getResource(JavaFileManager.Location location, CharSequence moduleAndPackage, CharSequence relativeName) throws IOException {
            if (location == StandardLocation.CLASS_OUTPUT) {
                Path file = output.resolve(path(moduleAndPackage, relativeName));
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

        private Path file(String path) throws IOException {
            Path file = output.resolve(path);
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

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

import io.micronaut.annotation.processing.JavaAnnotationMetadataBuilder;
import io.micronaut.annotation.processing.visitor.JavaVisitorContext;
import io.micronaut.core.annotation.Experimental;
import io.micronaut.core.convert.ArgumentConversionContext;
import io.micronaut.core.convert.value.MutableConvertibleValues;
import io.micronaut.core.convert.value.MutableConvertibleValuesMap;
import io.micronaut.expressions.context.ExpressionCompilationContextFactory;
import io.micronaut.inject.annotation.AnnotationBuilderRegistrations;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.Element;
import io.micronaut.inject.ast.ElementFactory;
import io.micronaut.inject.ast.annotation.ElementAnnotationMetadataFactory;
import io.micronaut.inject.ast.beans.BeanElementBuilder;
import io.micronaut.inject.visitor.VisitorContext;
import io.micronaut.inject.writer.GeneratedFile;
import org.jspecify.annotations.Nullable;

import javax.tools.Diagnostic;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * The visitor context of a TypeScript compilation. The Java compilation that hosts it writes the classes and the
 * messages and knows the Java types; the TypeScript types and their annotation metadata come from the sources.
 *
 * @since 5.4.0
 */
@Experimental
public final class TypeScriptVisitorContext implements VisitorContext {

    private static final String CLASS_SUFFIX = ".class";
    private static final String META_INF = "META-INF/";
    private static final String MICRONAUT_METADATA = "META-INF/micronaut/";

    private final TypeScriptProcessingEnvironment environment;
    private final JavaVisitorContext java;
    private final MutableConvertibleValues<Object> attributes = new MutableConvertibleValuesMap<>();
    // where the files that are written through this context are noted, by their path below the class output
    private @Nullable Set<String> written;
    // the classes each Java type was written for whose source a visitor wrote
    private final Map<String, Set<String>> generatedFor = new HashMap<>();
    // The directory the classes and resources are written to, where the build names it: they are then written there
    // and not handed to the Java compiler, which for every file it is handed looks the name up on the whole class
    // path, and through every file handed to it before
    private @Nullable Path output;
    private final Set<Path> directories = new java.util.HashSet<>();

    TypeScriptVisitorContext(TypeScriptProcessingEnvironment environment) {
        this.environment = environment;
        this.java = environment.java();
    }

    /**
     * @return The context of the Java compilation that hosts the TypeScript one
     */
    public JavaVisitorContext getJavaVisitorContext() {
        return java;
    }

    @Override
    public Language getLanguage() {
        return Language.TYPESCRIPT;
    }

    @Override
    public ElementFactory<?, ?, ?, ?> getElementFactory() {
        // no element is created from a native type of TypeScript by a visitor yet
        return java.getElementFactory();
    }

    @Override
    public ElementAnnotationMetadataFactory getElementAnnotationMetadataFactory() {
        return environment.metadataFactory();
    }

    @Override
    public ExpressionCompilationContextFactory getExpressionCompilationContextFactory() {
        return java.getExpressionCompilationContextFactory();
    }

    @Override
    public JavaAnnotationMetadataBuilder getAnnotationMetadataBuilder() {
        return environment.metadataBuilder();
    }

    @Override
    public AnnotationBuilderRegistrations getAnnotationBuilderRegistrations() {
        return java.getAnnotationBuilderRegistrations();
    }

    @Override
    public Optional<ClassElement> getClassElement(String name) {
        ClassElement declared = environment.findClassElement(name);
        return declared != null ? Optional.of(declared) : java.getClassElement(name);
    }

    @Override
    public Optional<ClassElement> getClassElement(String name, ElementAnnotationMetadataFactory annotationMetadataFactory) {
        ClassElement declared = environment.findClassElement(name);
        // The factory is the caller's to choose: one that reads only keeps what the caller adds to the element to
        // itself. The interface a listener method is adapted to is asked for that way, once for every method, and
        // each adds the method it adapts. A factory of Java elements builds nothing for a TypeScript one.
        if (declared instanceof TypeScriptClassElement typeScript && annotationMetadataFactory instanceof TypeScriptElementAnnotationMetadataFactory) {
            return Optional.of(typeScript.withMetadataFactory(annotationMetadataFactory));
        }
        return declared != null ? Optional.of(declared) : java.getClassElement(name, annotationMetadataFactory);
    }

    @Override
    public ClassElement[] getClassElements(String aPackage, String... stereotypes) {
        // The Java type that stands for a TypeScript one carries no annotation: the element of the source has them
        boolean all = List.of(stereotypes).equals(List.of("*"));
        List<ClassElement> found = new ArrayList<>();
        for (ClassElement element : java.getClassElements(aPackage, "*")) {
            if (environment.isHelper(element.getName())) {
                continue;
            }
            ClassElement declared = environment.findClassElement(element.getName());
            ClassElement selected = declared != null ? declared : element;
            if (all || Arrays.stream(stereotypes).anyMatch(selected::hasStereotype)) {
                found.add(selected);
            }
        }
        return found.toArray(ClassElement.ZERO_CLASS_ELEMENTS);
    }

    @Override
    public BeanElementBuilder registerBean(ClassElement beanType, Element... originatingElements) {
        return java.registerBean(beanType, originatingElements);
    }

    @Override
    public Map<String, String> getOptions() {
        return java.getOptions();
    }

    @Override
    public void info(String message, @Nullable Element element) {
        print(Diagnostic.Kind.NOTE, message, element);
    }

    @Override
    public void info(String message) {
        java.info(message);
    }

    @Override
    public void fail(String message, @Nullable Element element) {
        print(Diagnostic.Kind.ERROR, message, element);
    }

    @Override
    public void warn(String message, @Nullable Element element) {
        print(Diagnostic.Kind.WARNING, message, element);
    }

    private void print(Diagnostic.Kind kind, String message, @Nullable Element element) {
        // The message is reported on the Java element that stands for the declaration, which is what the Java
        // compiler knows, and says itself where the declaration is written in the TypeScript source
        if (element instanceof AbstractTypeScriptElement provider) {
            String position = position(element);
            String text = position == null ? message : position + ": " + message;
            javax.lang.model.element.Element reported;
            try {
                reported = provider.element();
            } catch (IllegalStateException e) {
                // said before the Java types are written: the message still names the place in the source
                reported = null;
            }
            if (reported != null) {
                java.getMessager().printMessage(kind, text, reported);
            } else {
                java.getMessager().printMessage(kind, text);
            }
        } else if (kind == Diagnostic.Kind.ERROR) {
            java.fail(message, element);
        } else if (kind == Diagnostic.Kind.WARNING) {
            java.warn(message, element);
        } else {
            java.info(message, element);
        }
    }

    // The source and the line of the declaration an element stands for
    private @Nullable String position(@Nullable Element element) {
        if (element instanceof io.micronaut.inject.ast.ParameterElement parameter) {
            return position(parameter.getMethodElement());
        }
        if (element instanceof io.micronaut.inject.ast.ConstructorElement constructor) {
            return environment.position(constructor.getDeclaringType().getName(), "constructor");
        }
        if (element instanceof io.micronaut.inject.ast.MemberElement member) {
            return environment.position(member.getDeclaringType().getName(), member.getName());
        }
        return element instanceof ClassElement type ? environment.position(type.getName(), null) : null;
    }

    /**
     * @param into Receives the path below the class output of every file written through this context from now
     *     on, or null to stop
     */
    void noteWritten(@Nullable Set<String> into) {
        written = into;
    }

    /**
     * @return The names of the classes each Java type was written for whose source a visitor wrote, by the name of
     *     the Java type, as the visitor said them. An element that is no class counts as the class that declares it,
     *     and one that is of no class as an empty name.
     */
    Map<String, Set<String>> generatedFor() {
        return generatedFor;
    }

    private static String classOf(Element element) {
        if (element instanceof io.micronaut.inject.ast.ParameterElement parameter) {
            return parameter.getMethodElement().getDeclaringType().getName();
        }
        if (element instanceof io.micronaut.inject.ast.MemberElement member) {
            return member.getDeclaringType().getName();
        }
        return element instanceof ClassElement type ? type.getName() : "";
    }

    /**
     * @param directory The class output of the build, which the classes and the resources are written to from
     *     now on; null to hand them to the Java compiler
     */
    void writeTo(@Nullable Path directory) {
        output = directory;
    }

    // The file of the class output a path names, with its directory there
    private Path file(Path directory, String path) throws IOException {
        Path file = directory.resolve(path);
        Path parent = file.getParent();
        if (parent != null && directories.add(parent)) {
            Files.createDirectories(parent);
        }
        return file;
    }

    private OutputStream classFile(Path directory, String classname) throws IOException {
        return new java.io.BufferedOutputStream(Files.newOutputStream(file(directory, classname.replace('.', '/') + CLASS_SUFFIX)));
    }

    // An entry of an index: a file that is named by the class, with nothing in it
    private boolean serviceEntry(String type, String classname) {
        Path directory = output;
        if (directory == null) {
            return false;
        }
        try {
            Files.write(file(directory, MICRONAUT_METADATA + type + "/" + classname), new byte[0]);
            return true;
        } catch (IOException e) {
            throw new java.io.UncheckedIOException("Unable to write the entry of " + classname + " for " + type, e);
        }
    }

    private void wrote(String path) {
        Set<String> into = written;
        if (into != null) {
            into.add(path);
        }
    }

    @Override
    public OutputStream visitClass(String classname, @Nullable Element originatingElement) throws IOException {
        wrote(classname.replace('.', '/') + CLASS_SUFFIX);
        Path directory = output;
        if (directory != null) {
            return classFile(directory, classname);
        }
        return java.visitClass(classname, originatingElement);
    }

    @Override
    public OutputStream visitClass(String classname, Element... originatingElements) throws IOException {
        wrote(classname.replace('.', '/') + CLASS_SUFFIX);
        Path directory = output;
        if (directory != null) {
            return classFile(directory, classname);
        }
        return java.visitClass(classname, originatingElements);
    }

    @Override
    public void visitServiceDescriptor(String type, String classname) {
        wrote(MICRONAUT_METADATA + type + "/" + classname);
        if (serviceEntry(type, classname)) {
            return;
        }
        java.visitServiceDescriptor(type, classname);
    }

    @Override
    public void visitServiceDescriptor(String type, String classname, Element originatingElement) {
        wrote(MICRONAUT_METADATA + type + "/" + classname);
        if (serviceEntry(type, classname)) {
            return;
        }
        java.visitServiceDescriptor(type, classname, originatingElement);
    }

    @Override
    public Optional<GeneratedFile> visitMetaInfFile(String path, Element... originatingElements) {
        wrote(META_INF + path);
        Path directory = output;
        if (directory != null) {
            try {
                return Optional.of(new WrittenFile(file(directory, META_INF + path), META_INF + path));
            } catch (IOException e) {
                throw new java.io.UncheckedIOException("Unable to write META-INF/" + path, e);
            }
        }
        return java.visitMetaInfFile(path, originatingElements);
    }

    @Override
    public Optional<GeneratedFile> visitGeneratedFile(String path) {
        wrote(path);
        return java.visitGeneratedFile(path);
    }

    @Override
    public Optional<GeneratedFile> visitGeneratedFile(String path, Element... originatingElements) {
        wrote(path);
        return java.visitGeneratedFile(path, originatingElements);
    }

    @Override
    public Optional<GeneratedFile> visitGeneratedSourceFile(String packageName, String fileNameWithoutExtension, Element... originatingElements) {
        // the Java compiler writes the classes of the source, and the processors what they write for those
        Set<String> classes = generatedFor.computeIfAbsent(packageName.isEmpty() ? fileNameWithoutExtension : packageName + "." + fileNameWithoutExtension, ignored -> new HashSet<>());
        for (Element element : originatingElements) {
            classes.add(classOf(element));
        }
        return java.visitGeneratedSourceFile(packageName, fileNameWithoutExtension, originatingElements);
    }

    @Override
    public void finish() {
        java.finish();
    }

    @Override
    public MutableConvertibleValues<Object> put(CharSequence key, @Nullable Object value) {
        return attributes.put(key, value);
    }

    @Override
    public MutableConvertibleValues<Object> remove(CharSequence key) {
        return attributes.remove(key);
    }

    @Override
    public MutableConvertibleValues<Object> clear() {
        return attributes.clear();
    }

    @Override
    public Set<String> names() {
        return attributes.names();
    }

    @Override
    public Collection<Object> values() {
        return attributes.values();
    }

    @Override
    public <T> Optional<T> get(CharSequence name, ArgumentConversionContext<T> conversionContext) {
        return attributes.get(name, conversionContext);
    }

    /**
     * A file of the class output that is written where it is.
     *
     * @param file The file
     * @param name Its path below the class output
     */
    private record WrittenFile(Path file, String name) implements GeneratedFile {

        @Override
        public java.net.URI toURI() {
            return file.toUri();
        }

        @Override
        public String getName() {
            return name;
        }

        @Override
        public java.io.InputStream openInputStream() throws IOException {
            return Files.newInputStream(file);
        }

        @Override
        public OutputStream openOutputStream() throws IOException {
            return new java.io.BufferedOutputStream(Files.newOutputStream(file));
        }

        @Override
        public java.io.Reader openReader() throws IOException {
            return Files.newBufferedReader(file);
        }

        @Override
        public CharSequence getTextContent() throws IOException {
            return Files.readString(file);
        }

        @Override
        public java.io.Writer openWriter() throws IOException {
            return Files.newBufferedWriter(file);
        }
    }
}

/*
 * Copyright 2017-2020 original authors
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
package io.micronaut.inject.visitor;

import io.micronaut.core.annotation.Experimental;
import io.micronaut.core.annotation.Internal;
import org.jspecify.annotations.Nullable;
import io.micronaut.core.convert.value.MutableConvertibleValues;
import io.micronaut.expressions.context.ExpressionCompilationContextFactory;
import io.micronaut.inject.annotation.AbstractAnnotationMetadataBuilder;
import io.micronaut.inject.annotation.AnnotationBuilderRegistrations;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.Element;
import io.micronaut.inject.ast.ElementFactory;
import io.micronaut.inject.ast.PackageElement;
import io.micronaut.inject.ast.annotation.ElementAnnotationMetadataFactory;
import io.micronaut.inject.ast.beans.BeanElementBuilder;
import io.micronaut.inject.writer.ByteCodeWriterUtils;
import io.micronaut.inject.writer.ClassWriterOutputVisitor;
import io.micronaut.inject.writer.GeneratedFile;
import io.micronaut.inject.writer.TypeHierarchyWriter;
import io.micronaut.sourcegen.model.ObjectDef;

import java.io.IOException;
import java.io.OutputStream;
import java.lang.annotation.RetentionPolicy;
import java.net.URI;
import java.net.URL;
import java.nio.file.Path;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Provides a way for {@link TypeElementVisitor} classes to log messages during compilation and fail compilation.
 *
 * @author James Kleeh
 * @author Graeme Rocher
 * @since 1.0
 */
public interface VisitorContext extends MutableConvertibleValues<Object>, ClassWriterOutputVisitor {

    String MICRONAUT_BASE_OPTION_NAME = "micronaut";
    String MICRONAUT_PROCESSING_PROJECT_DIR = "micronaut.processing.project.dir";
    String MICRONAUT_PROCESSING_GROUP = "micronaut.processing.group";
    String MICRONAUT_PROCESSING_MODULE = "micronaut.processing.module";
    String MICRONAUT_PROCESSING_USE_CONTEXT_CLASSLOADER = "micronaut.processing.use.context.classloader";
    /**
     * Writes what the processors generate as Java source, which javac compiles in a later round, instead of as
     * bytecode. A module sets it where its annotation processor path carries a Java source generator in place of the
     * sourcegen bytecode writer.
     *
     * @since 5.3
     */
    String MICRONAUT_PROCESSING_JAVA_SOURCE = "micronaut.processing.java.source";

    /**
     * @return The visitor context's language.
     * @since 4.2.0
     */
    Language getLanguage();

    /**
     * Gets the element factory for this visitor context.
     *
     * @return The element factory
     * @since 2.3.0
     */
    ElementFactory<?, ?, ?, ?> getElementFactory();

    /**
     * Gets the element annotation metadata factory.
     *
     * @return The element annotation metadata factory
     * @since 4.0.0
     */
    ElementAnnotationMetadataFactory getElementAnnotationMetadataFactory();

    /**
     * @return The expression compilation context factory.
     * @since 4.0.0
     */
    @Experimental
    ExpressionCompilationContextFactory getExpressionCompilationContextFactory();

    /**
     * Gets the annotation metadata builder.
     *
     * @return The annotation metadata builder
     *
     * @since 4.0.0
     */
    @Internal
    AbstractAnnotationMetadataBuilder<?, ?> getAnnotationMetadataBuilder();

    /**
     * Resolves the default values declared by the given annotation type.
     *
     * <p>Every member that declares a default is reported, whatever the shape of the default: a constant, an enum
     * constant (reported as the constant's name), a class literal (reported as an
     * {@link io.micronaut.core.annotation.AnnotationClassValue}), an array (including the empty array), a nested
     * annotation (reported as an {@link io.micronaut.core.annotation.AnnotationValue}) and the empty string. Java,
     * Kotlin and Groovy report the same defaults for the equivalent annotation.</p>
     *
     * <p>Python reports the same defaults for a decorator declared as an annotation, with two differences its model
     * forces. A decorator member cannot declare another decorator application as its default, so there is no nested
     * annotation default. And a class reference or list default is only reported as an
     * {@link io.micronaut.core.annotation.AnnotationClassValue} or an array once the generated Java annotation type
     * exists; until then, while the Python class that declares the decorator is visited, it is reported as the class
     * name or a {@link java.util.List}. A default expression the Python processor cannot read declares no default.</p>
     *
     * <p>This is deliberately more complete than the defaults carried by the written annotation metadata and read
     * back through {@link io.micronaut.core.annotation.AnnotationValue#getDefaultValues()}, which omits empty string
     * defaults to keep the generated metadata small. Use this method when "no default" has to be told apart from
     * "the default is the empty string" &mdash; for instance when comparing two annotations member by member.</p>
     *
     * <p>Under KSP the defaults of an annotation type are only resolvable when the annotation is used at least once
     * in the compilation round, because KSP models member defaults on the annotation usage rather than on the
     * annotation class declaration. An unused annotation type reports no defaults.</p>
     *
     * @param annotationName The annotation type name
     * @return The default values, or an empty map if the annotation type cannot be resolved
     * @since 5.1.0
     */
    @Experimental
    default Map<CharSequence, Object> getAnnotationDefaultValues(String annotationName) {
        return getAnnotationMetadataBuilder().getAnnotationDefaultValues(annotationName);
    }

    /**
     * Resolves the retention policy declared by the given annotation type.
     *
     * @param annotationName The annotation type name
     * @return The retention policy, or {@link RetentionPolicy#RUNTIME} if the annotation type cannot be resolved
     * @since 5.1.0
     */
    @Experimental
    default RetentionPolicy getAnnotationRetentionPolicy(String annotationName) {
        return getAnnotationMetadataBuilder().getRetentionPolicy(annotationName);
    }

    /**
     * Registers an {@link io.micronaut.core.annotation.AnnotationBuilder} for an annotation type, as if the type were
     * listed in {@link io.micronaut.core.annotation.RegisterAnnotations}, so that
     * {@link io.micronaut.core.annotation.AnnotationBuilder#find(Class)} creates and reads annotations of the type
     * without reflection. A visitor calls it for an annotation type it encounters, which can be declared in the
     * compilation or come from a library. The annotation types of the members, and of the members of those, get a
     * builder too.
     *
     * <p>The builders are owned by the type of the first originating element: the type itself, the type that
     * declares a member, or the {@code package-info} of a package. They are written next to it, named after it as
     * those of {@link io.micronaut.core.annotation.RegisterAnnotations} are, so that they are written again whenever
     * the owner is in an incremental compilation, and they are written once per owner and annotation type in the
     * compilation, however many visitors register them. To have a single builder for an annotation type declared in
     * the compilation, register it with the declaration of the annotation type as the originating element. Other
     * owners and modules can have a builder for the same annotation type: they are the same, and at runtime the
     * registry picks one.</p>
     *
     * <p>Every originating element is reported to the compiler. The builders are written when they are registered,
     * as for {@link #registerBean(ClassElement, Element...)}: registering from
     * {@link TypeElementVisitor#finish(VisitorContext)} is not portable.</p>
     *
     * @param annotationType      The annotation type
     * @param originatingElements The originating elements, at least one; the first is a type, a member of a type or
     *                            a package of the compilation
     * @throws IllegalArgumentException if no originating element is given, or the first one is of another kind
     * @throws io.micronaut.inject.processing.ProcessingException if the type is not an annotation, or the annotation
     *                                                             type, the annotation type or enum type of a member,
     *                                                             or a type enclosing those, is not public
     * @since 5.3.0
     */
    @Experimental
    default void registerAnnotationBuilder(ClassElement annotationType, Element... originatingElements) {
        getAnnotationBuilderRegistrations().register(annotationType, this, originatingElements);
    }

    /**
     * The annotation builders registered in the compilation. A language processor shares them between its visitor
     * contexts.
     *
     * @return The annotation builders of the compilation
     * @since 5.3.0
     */
    @Internal
    default AnnotationBuilderRegistrations getAnnotationBuilderRegistrations() {
        return AnnotationBuilderRegistrations.forCompilation(this);
    }

    /**
     * Allows printing informational messages.
     *
     * @param message The message
     * @param element The element
     */
    void info(String message, @Nullable Element element);

    /**
     * Allows printing informational messages.
     *
     * @param message The message
     */
    void info(String message);

    /**
     * Allows failing compilation for a given element with the given message.
     *
     * @param message The message
     * @param element The element
     */
    void fail(String message, @Nullable Element element);

    /**
     * Allows printing a warning for the given message and element.
     *
     * @param message The message
     * @param element The element
     */
    void warn(String message, @Nullable Element element);

    /**
     * @return The visitor configuration
     */
    default VisitorConfiguration getConfiguration() {
        return VisitorConfiguration.DEFAULT;
    }

    /**
     * Visit a file within the META-INF directory.
     *
     * @param path The path to the file
     * @return An optional file it was possible to create it
     */
    @Override
    @Experimental
    Optional<GeneratedFile> visitMetaInfFile(String path, Element... originatingElements);

    /**
     * Visit a file that will be located within the generated source directory.
     *
     * @param path The path to the file
     * @return An optional file it was possible to create it
     */
    @Override
    @Experimental
    Optional<GeneratedFile> visitGeneratedFile(String path);


    /**
     * Obtain a set of resources from the user classpath.
     *
     * @param path The path
     * @return An iterable of resources
     */
    @Experimental
    default Iterable<URL> getClasspathResources(String path) {
        return Collections.emptyList();
    }

    /**
     * Obtain the project directory.
     *
     * @return An optional wrapping the project directory
     */
    default Optional<Path> getProjectDir() {
        Optional<Path> projectDir = get(MICRONAUT_PROCESSING_PROJECT_DIR, Path.class);
        if (projectDir.isPresent()) {
            return projectDir;
        }
        // let's find the projectDir
        Optional<GeneratedFile> dummyFile = visitGeneratedFile("dummy");
        if (dummyFile.isPresent()) {
            URI uri = dummyFile.get().toURI();
            // happens in tests 'mem:///CLASS_OUTPUT/dummy'
            if (uri.getScheme() != null && !uri.getScheme().equals("mem")) {
                // assume files are generated in 'build' or 'target' directories
                Path dummy = Path.of(uri).normalize();
                while (dummy != null) {
                    Path dummyFileName = dummy.getFileName();
                    if (dummyFileName != null && ("build".equals(dummyFileName.toString()) || "target".equals(dummyFileName.toString()))) {
                        projectDir = Optional.ofNullable(dummy.getParent());
                        put(MICRONAUT_PROCESSING_PROJECT_DIR, dummy.getParent());
                        break;
                    }
                    dummy = dummy.getParent();
                }
            }
        }

        return projectDir;
    }

    /**
     * Provide the Path to the annotation processing classes output directory, i.e. the parent of META-INF.
     *
     * <p>This might, for example, be used as a convenience for {@link TypeElementVisitor} classes to provide
     * relative path strings to {@link VisitorContext#addGeneratedResource(String)}</p>
     * <pre>
     * Path resource = ... // absolute path to the resource
     * visitorContext.getClassesOutputPath().ifPresent(path ->
     *     visitorContext.addGeneratedResource(path.relativize(resource).toString()));
     * </pre>
     *
     * @return Path pointing to the classes output directory
     */
    @Experimental
    default Optional<Path> getClassesOutputPath() {
        Optional<GeneratedFile> dummy = visitMetaInfFile("dummy", Element.EMPTY_ELEMENT_ARRAY);
        if (dummy.isPresent()) {
            // we want the parent directory of META-INF/dummy
            Path parent = Path.of(dummy.get().toURI()).getParent();
            if (parent == null) {
                return Optional.empty();
            }
            Path classesOutputDir = parent.getParent();
            return Optional.ofNullable(classesOutputDir);
        }
        return Optional.empty();
    }

    /**
     * This method will look up another class element by name. If it cannot be found an empty optional will be returned.
     *
     * @param name The name
     * @return The class element
     */
    default Optional<ClassElement> getClassElement(String name) {
        return Optional.empty();
    }

    /**
     * This method will look up another class element by name. If it cannot be found an empty optional will be returned.
     *
     * @param name                      The name
     * @param annotationMetadataFactory The element annotation metadata factory
     * @return The class element
     * @since 4.0.0
     */
    default Optional<ClassElement> getClassElement(String name, ElementAnnotationMetadataFactory annotationMetadataFactory) {
        return Optional.empty();
    }

    /**
     * This method will look up another class element by name. If it cannot be found an exception thrown.
     *
     * @param name                      The name
     * @param annotationMetadataFactory The element annotation metadata factory
     * @return The class element
     * @since 4.0.0
     */
    default ClassElement getRequiredClassElement(String name, ElementAnnotationMetadataFactory annotationMetadataFactory) {
        return getClassElement(name, annotationMetadataFactory).orElseThrow(() -> new IllegalStateException("Unknown type: " + name));
    }

    /**
     * This method will look up another class element by name. If it cannot be found an empty optional will be returned.
     *
     * @param type The name
     * @return The class element
     */
    default Optional<ClassElement> getClassElement(Class<?> type) {
        if (type != null) {
            return getClassElement(type.getName());
        }
        return Optional.empty();
    }

    /**
     * Returns the resolver for language-specific injection point shapes.
     *
     * @return The injection point resolver
     * @since 5.2.0
     */
    @Experimental
    default BeanDefinitionInjectionPointResolver getBeanDefinitionInjectionPointResolver() {
        return BeanDefinitionInjectionPointResolver.NONE;
    }

    /**
     * Find all the classes within the given package and having the given annotation.
     *
     * @param aPackage    The package
     * @param stereotypes The stereotypes
     * @return The class elements
     */
    default ClassElement[] getClassElements(String aPackage, String... stereotypes) {
        return ClassElement.ZERO_CLASS_ELEMENTS;
    }

    /**
     * Find all the classes within the given package.
     *
     * @param packageElement    The package
     * @return The class elements
     * @see 4.10
     */
    default List<ClassElement> getClassElements(PackageElement packageElement) {
        return List.of(getClassElements(packageElement.getName(), "*"));
    }

    /**
     * The annotation processor environment custom options.
     * <p><b>All options names MUST start with {@link VisitorContext#MICRONAUT_BASE_OPTION_NAME}</b></p>
     *
     * @return A Map with annotation processor runtime options
     * @see javax.annotation.processing.ProcessingEnvironment#getOptions()
     */
    @Experimental
    default Map<String, String> getOptions() {
        return Collections.emptyMap();
    }

    /**
     * Provide a collection of generated classpath resources that other TypeElement visitors might want to consume.
     * The generated resources are intended to be strings paths relative to the classpath root.
     *
     * @return a possibly empty collection of resource paths
     * @deprecated No longer used
     */
    @Deprecated(forRemoval = true, since = "4.10")
    @Experimental
    default Collection<String> getGeneratedResources() {
        info("EXPERIMENTAL: Compile time resource contribution to the context is experimental", null);
        return Collections.emptyList();
    }

    /**
     * Some TypeElementVisitors generate classpath resources that other visitors might be interested in.
     * The generated resources are intended to be strings paths relative to the classpath root
     *
     * @param resource the relative path to add
     * @deprecated No longer used
     */
    @Deprecated(forRemoval = true, since = "4.10")
    @Experimental
    default void addGeneratedResource(String resource) {
        info("EXPERIMENTAL: Compile time resource contribution to the context is experimental", null);
    }

    /**
     * Whether what the processors generate is written as the source of this context's language, which the compiler
     * compiles in a later round, instead of as bytecode. Generation differs where source has to compile: a class
     * literal, for one, needs a class the compilation can resolve, while bytecode can fall back at runtime.
     *
     * @return Whether source is written
     * @see #MICRONAUT_PROCESSING_JAVA_SOURCE
     * @since 5.3
     */
    default boolean isWritingJavaSource() {
        return false;
    }

    /**
     * Writes the given object definition. The default implementation generates bytecode directly using
     * {@code sourcegen-bytecode-writer}. Language specific implementations may override this to use a different
     * {@code SourceGenerator}, for example one that writes actual source code.
     *
     * @param objectDef            The object definition to write
     * @param originatingElements  The originating elements
     * @throws IOException If an error occurs writing the class
     * @since 5.2
     */
    @Internal
    default void visitObjectDef(ObjectDef objectDef, Element... originatingElements) throws IOException {
        try (OutputStream outputStream = visitClass(objectDef.getName(), originatingElements)) {
            outputStream.write(ByteCodeWriterUtils.writeByteCode(objectDef, this));
        }
    }

    /**
     * Registers a bean of the given type, which may be a class of the compilation or one already compiled, for
     * example a class of a library. A bean definition is written for it, as if the type were annotated as a bean,
     * with the annotations put on the returned builder, and without generating any source.
     *
     * <p>Unlike {@link ClassElement#addAssociatedBean(ClassElement)}, which a visitor calls on the class it is visiting,
     * this method can be called with any element of the compilation as origin, and with several origins, so a bean
     * can be registered from {@link TypeElementVisitor#finishRound(VisitorContext)} for what a whole round contained.</p>
     *
     * <p>The definition is named after the first originating element, which must be a class or a method of the
     * compilation. The originating elements are reported to the compiler: an incremental build that recompiles or
     * deletes one of them replaces or deletes the definition. Under javac, Gradle tracks the files of an isolating
     * processor by the top level types of their originating elements, and disables incremental annotation processing
     * when a file has none or several of them, so that the subsequent affected compilations compile all sources: a
     * definition written during the rounds is therefore reported to Gradle with its first originating element only,
     * and one written once every round is over without originating element, since it follows from the whole
     * compilation, see {@link TypeElementVisitor#finishCompilation(VisitorContext)}.</p>
     *
     * <p>The definition is written with the beans of the current round, see
     * {@link TypeElementVisitor#finishRound(VisitorContext)}. To register a bean once every round is over, for what
     * the whole compilation contained, register it from {@link TypeElementVisitor#finishCompilation(VisitorContext)}.
     * Registering from {@link TypeElementVisitor#finish(VisitorContext)} is not portable: javac calls it in every
     * round, and KSP refuses it, because it has invalidated the elements of the compilation by then.</p>
     *
     * <p>Like {@link ClassElement#addAssociatedBean(ClassElement)}, it can only be called from an
     * {@link TypeElementVisitor.VisitorKind#ISOLATING} visitor.</p>
     *
     * @param beanType            The bean type
     * @param originatingElements The originating elements, at least one
     * @return The builder of the bean
     * @throws IllegalArgumentException if no originating element is given, or the first one is neither a class nor a
     *                                  method of the compilation
     * @throws UnsupportedOperationException if the compiler does not support registering beans
     * @since 5.3.0
     */
    @Experimental
    default BeanElementBuilder registerBean(ClassElement beanType, Element... originatingElements) {
        throw new UnsupportedOperationException("Registering beans is not supported by the " + getLanguage() + " processor");
    }

    /**
     * Records the generic hierarchy of a type, which {@link io.micronaut.core.type.TypeHierarchies#find(Class)} finds
     * at run time as a {@link io.micronaut.core.type.TypeHierarchy}: its type variables with their bounds, its generic
     * superclass and its generic interfaces, as declared. The type can be any class the compilation sees, a class of
     * a library or of the JDK included. The record is a small generated class, written once per type and top-level
     * class of the first originating element, however many times the type is recorded from there; a type recorded from
     * several classes has a record for each, and the lookup prefers one in the package of the type. A parameterized usage of the type, the
     * {@code Box<String>} of a field, records the declaration {@code Box<T>}.
     *
     * <p>The record is named after the type and the top-level class of the first originating element, which owns the
     * record and its service entry, and written into the package of that element, or into
     * the package of the type when the type itself is not public. A super type the record cannot name from its package
     * is left out of it and named in {@link io.micronaut.core.type.TypeHierarchy#getOmittedSuperTypeNames()}; a visitor
     * that needs to know what was left out calls {@link #recordTypeHierarchy(ClassElement, Element...)} instead. Every
     * originating element is reported to the compiler, as for {@link #registerBean(ClassElement, Element...)}, and the
     * same rule applies: the record is written with the round, and recording from
     * {@link TypeElementVisitor#finish(VisitorContext)} is not portable.</p>
     *
     * @param type                The type
     * @param originatingElements The originating elements, at least one; the first must be a class, a member or a
     *                            package of the compilation
     * @return The name of the record
     * @throws IllegalArgumentException if no originating element is given, or the first one is of another kind
     * @throws io.micronaut.inject.processing.ProcessingException if no record can describe the type, see
     *                                                             {@link #tryRecordTypeHierarchy(ClassElement, Element...)}
     * @since 5.3.0
     */
    @Experimental
    default String importTypeHierarchy(ClassElement type, Element... originatingElements) {
        return recordTypeHierarchy(type, originatingElements).getClassName();
    }

    /**
     * Records the generic hierarchy of a type as {@link #importTypeHierarchy(ClassElement, Element...)} does, and
     * reports what the record leaves out: the super types it cannot name from its package, by the names the record
     * lists at run time.
     *
     * @param type                The type
     * @param originatingElements The originating elements, at least one; the first must be a class, a member or a
     *                            package of the compilation
     * @return The name of the record and the names of the super types it leaves out
     * @throws IllegalArgumentException if no originating element is given, or the first one is of another kind
     * @throws io.micronaut.inject.processing.ProcessingException if no record can describe the type, see
     *                                                             {@link #tryRecordTypeHierarchy(ClassElement, Element...)}
     * @since 5.3.0
     */
    @Experimental
    default TypeHierarchyRecord recordTypeHierarchy(ClassElement type, Element... originatingElements) {
        return TypeHierarchyWriter.write(typeHierarchyDeclaration(type), this, originatingElements);
    }

    /**
     * Records the generic hierarchy of a type as {@link #recordTypeHierarchy(ClassElement, Element...)} does, unless
     * no record can describe the type: a type whose variables are bounded by a class the record cannot name, a type
     * that is or extends an inner class of a generic class, or a type of the JDK that is not public. Those fail the
     * compilation when recorded with the other methods, with the reason; here nothing is written and nothing is
     * returned, for a visitor that keeps a description of its own in that case. A record that cannot be written for
     * another reason still fails the compilation.
     *
     * @param type                The type
     * @param originatingElements The originating elements, at least one; the first must be a class, a member or a
     *                            package of the compilation
     * @return The name of the record and the names of the super types it leaves out, or empty when no record can
     * describe the type
     * @throws IllegalArgumentException if no originating element is given, or the first one is of another kind
     * @since 5.3.0
     */
    @Experimental
    default Optional<TypeHierarchyRecord> tryRecordTypeHierarchy(ClassElement type, Element... originatingElements) {
        return TypeHierarchyWriter.writeIfRecordable(typeHierarchyDeclaration(type), this, originatingElements);
    }

    private ClassElement typeHierarchyDeclaration(ClassElement type) {
        // the declaration, not the usage that was passed: Box<String> records Box<T> and its supertypes in terms of T
        return type.getTypeArguments().isEmpty() ? type : getClassElement(type.getName()).orElse(type);
    }

    /**
     * The languages that are supported in source code generation.
     * Not all visitors may support all languages.
     *
     * @since 4.2.0
     */
    enum Language {
        JAVA("Java"),
        GROOVY("Groovy"),
        KOTLIN("Kotlin"),
        PYTHON("Python"),
        SCALA("Scala");

        private final String displayName;

        Language(String displayName) {
            this.displayName = displayName;
        }

        @Override
        public String toString() {
            return displayName;
        }
    }
}

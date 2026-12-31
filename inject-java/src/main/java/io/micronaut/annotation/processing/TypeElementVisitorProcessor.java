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
package io.micronaut.annotation.processing;

import io.micronaut.annotation.processing.visitor.JavaClassElement;
import io.micronaut.annotation.processing.visitor.JavaElementFactory;
import io.micronaut.annotation.processing.visitor.JavaNativeElement;
import io.micronaut.context.annotation.Requires;
import io.micronaut.context.visitor.VisitorUtils;
import io.micronaut.core.annotation.Generated;
import io.micronaut.core.annotation.NextMajorVersion;
import io.micronaut.core.io.service.SoftServiceLoader;
import io.micronaut.core.order.OrderUtil;
import io.micronaut.core.util.StringUtils;
import io.micronaut.core.version.VersionUtils;
import io.micronaut.inject.processing.definition.DefaultElementBeanDefinitionBuilderFactory;
import io.micronaut.inject.processing.definition.OutputObjectDef;
import io.micronaut.inject.annotation.AbstractAnnotationMetadataBuilder;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.ConstructorElement;
import io.micronaut.inject.ast.ElementQuery;
import io.micronaut.inject.ast.EnumConstantElement;
import io.micronaut.inject.ast.FieldElement;
import io.micronaut.inject.ast.MemberElement;
import io.micronaut.inject.ast.MethodElement;
import io.micronaut.inject.processing.ProcessingException;
import io.micronaut.inject.visitor.ElementPostponedToNextRoundException;
import io.micronaut.inject.visitor.TypeElementQuery;
import io.micronaut.inject.visitor.TypeElementVisitor;
import io.micronaut.inject.visitor.VisitorContext;
import io.micronaut.inject.visitor.util.ProcessorOptionsSystemProperties;
import io.micronaut.inject.writer.AbstractBeanDefinitionBuilder;
import io.micronaut.inject.writer.OriginatingElements;
import org.jspecify.annotations.Nullable;

import javax.annotation.processing.ProcessingEnvironment;
import javax.annotation.processing.RoundEnvironment;
import javax.annotation.processing.SupportedOptions;
import javax.lang.model.element.AnnotationMirror;
import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.TypeElement;
import javax.lang.model.type.TypeMirror;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * <p>The annotation processed used to execute type element visitors.</p>
 *
 * @author James Kleeh
 * @author graemerocher
 * @since 1.0
 */
@SupportedOptions({
    AbstractInjectAnnotationProcessor.MICRONAUT_PROCESSING_INCREMENTAL,
    AbstractInjectAnnotationProcessor.MICRONAUT_PROCESSING_ANNOTATIONS,
    VisitorContext.MICRONAUT_PROCESSING_PROJECT_DIR,
    VisitorContext.MICRONAUT_PROCESSING_GROUP,
    VisitorContext.MICRONAUT_PROCESSING_MODULE
})
public class TypeElementVisitorProcessor extends AbstractInjectAnnotationProcessor {

    /**
     * The annotations the Python compiler places on the Java classes it generates for the Python classes
     * and modules of a compilation, which it visits with every visitor before the Java round.
     */
    private static final List<String> PYTHON_GENERATED_ANNOTATIONS = List.of(
        "io.micronaut.context.python.annotation.PythonClass",
        "io.micronaut.context.python.annotation.PythonModule"
    );
    private static final String GENERATED_ANNOTATION = Generated.class.getName();
    private static final Set<String> VISITOR_WARNINGS;
    private static final Set<String> SUPPORTED_ANNOTATION_NAMES;

    static {

        final var warnings = new HashSet<String>();
        var names = new HashSet<String>();
        for (TypeElementVisitor<?, ?> typeElementVisitor : findCoreTypeElementVisitors(warnings)) {
            final Set<String> supportedAnnotationNames;
            try {
                supportedAnnotationNames = typeElementVisitor.getSupportedAnnotationNames();
            } catch (Throwable e) {
                // ignore if annotations are not on the classpath
                continue;
            }
            if (!supportedAnnotationNames.equals(Collections.singleton("*"))) {
                names.addAll(supportedAnnotationNames);
            }
        }
        SUPPORTED_ANNOTATION_NAMES = names;

        if (warnings.isEmpty()) {
            VISITOR_WARNINGS = Collections.emptySet();
        } else {
            VISITOR_WARNINGS = Collections.unmodifiableSet(warnings);
        }
    }

    @Nullable
    private List<LoadedVisitor> loadedVisitors;
    @Nullable
    private Collection<? extends TypeElementVisitor<?, ?>> typeElementVisitors;
    /**
     * The highest number of bean definitions written for each name in a round.
     */
    private final Map<String, Integer> beanNameCounts = new HashMap<>();

    /**
     * The visited annotation names.
     *
     * @return The names of all the visited annotations.
     */
    static Set<String> getVisitedAnnotationNames() {
        return SUPPORTED_ANNOTATION_NAMES;
    }

    @Override
    public synchronized void init(ProcessingEnvironment processingEnv) {
        super.init(processingEnv);

        Collection<? extends TypeElementVisitor<?, ?>> typeElementVisitors = findTypeElementVisitors();

        // set supported options as system properties to keep compatibility
        // in particular for micronaut-openapi, they are restored once the processing is over
        ProcessorOptionsSystemProperties.apply(processingEnv.getElementUtils(), processingEnv.getOptions());

        this.loadedVisitors = new ArrayList<>(typeElementVisitors.size());

        for (TypeElementVisitor<?, ?> visitor : typeElementVisitors) {
            TypeElementVisitor.VisitorKind visitorKind = visitor.getVisitorKind();
            TypeElementVisitor.VisitorKind incrementalProcessorKind = getIncrementalProcessorKind();

            if (incrementalProcessorKind == visitorKind) {
                try {
                    loadedVisitors.add(new LoadedVisitor(visitor, processingEnv));
                } catch (TypeNotPresentException | NoClassDefFoundError e) {
                    // ignored, means annotations referenced are not on the classpath
                }
            }
        }

        OrderUtil.reverseSort(loadedVisitors);

        for (LoadedVisitor loadedVisitor : loadedVisitors) {
            try {
                loadedVisitor.getVisitor().start(javaVisitorContext);
            } catch (Throwable e) {
                error("Error initializing type visitor [%s]: %s", loadedVisitor.getVisitor(), e.getMessage());
            }
        }
    }

    /**
     * Does this process have any visitors.
     *
     * @return True if visitors are present.
     */
    protected boolean hasVisitors() {
        for (TypeElementVisitor<?, ?> typeElementVisitor : findTypeElementVisitors()) {
            if (typeElementVisitor.getVisitorKind() == getVisitorKind()) {
                return true;
            }
        }
        return false;
    }

    /**
     * @return The loaded visitors.
     */
    protected List<LoadedVisitor> getLoadedVisitors() {
        return loadedVisitors;
    }

    /**
     * @return The incremental processor type.
     * @see #GRADLE_PROCESSING_AGGREGATING
     * @see #GRADLE_PROCESSING_ISOLATING
     */
    protected TypeElementVisitor.VisitorKind getIncrementalProcessorKind() {
        String type = getIncrementalProcessorType();
        if (type.equals(GRADLE_PROCESSING_AGGREGATING)) {
            return TypeElementVisitor.VisitorKind.AGGREGATING;
        }
        return TypeElementVisitor.VisitorKind.ISOLATING;
    }

    /**
     * Whether a loaded visitor aggregates the classes of the whole compilation, see
     * {@link TypeElementVisitor#aggregatesCompilation()}: the processor is then an aggregating processor of every
     * class for Gradle's incremental compilation, whatever the kind of its visitors.
     *
     * @return True if a loaded visitor aggregates the compilation
     * @since 5.3.0
     */
    protected boolean aggregatesCompilation() {
        if (loadedVisitors == null) {
            return false;
        }
        for (LoadedVisitor loadedVisitor : loadedVisitors) {
            if (loadedVisitor.getVisitor().aggregatesCompilation()) {
                return true;
            }
        }
        return false;
    }

    @Override
    public Set<String> getSupportedAnnotationTypes() {
        if (loadedVisitors == null || loadedVisitors.isEmpty()) {
            return Collections.emptySet();
        } else if (aggregatesCompilation()) {
            // Gradle processes again the classes an aggregating processor was given: all of them, so that a visitor
            // aggregating the compilation sees every class, and so that every file written for a class, now an
            // aggregating output, is written again
            return Collections.singleton("*");
        } else {
            return super.getSupportedAnnotationTypes();
        }
    }

    @Override
    public Set<String> getSupportedOptions() {
        Stream<String> baseOption = super.getSupportedOptions().stream().map(this::incrementalProcessingOption);
        Collection<? extends TypeElementVisitor<?, ?>> typeElementVisitors = findTypeElementVisitors();
        Stream<String> visitorsOptions = typeElementVisitors
            .stream()
            .map(TypeElementVisitor::getSupportedOptions)
            .flatMap(Collection::stream);
        Stream<String> visitorsAnnotationsOptions = typeElementVisitors
            .stream()
            .filter(this::hasSupportedOptionsAnnotation)
            .map(TypeElementVisitor::getClass)
            .map(cls -> (SupportedOptions) cls.getAnnotation(SupportedOptions.class))
            .flatMap((SupportedOptions supportedOptions) -> Arrays.stream(supportedOptions.value()));
        return Stream.of(baseOption, visitorsAnnotationsOptions, visitorsOptions)
            .flatMap(Stream::sequential)
            .collect(Collectors.toSet());
    }

    /**
     * Gradle reads the incremental processing option before any class is processed: a processor running a visitor
     * that aggregates the compilation is aggregating, so that Gradle processes every class again whenever a source
     * changes, even if the previous compilation wrote nothing for it.
     *
     * @param option A supported option
     * @return The option, or the aggregating one for the isolating one if a visitor aggregates the compilation
     */
    private String incrementalProcessingOption(String option) {
        return option.equals(GRADLE_PROCESSING_ISOLATING) && aggregatesCompilation() ? GRADLE_PROCESSING_AGGREGATING : option;
    }

    private boolean hasSupportedOptionsAnnotation(TypeElementVisitor<?, ?> visitor) {
        try {
            return visitor.getClass().isAnnotationPresent(SupportedOptions.class);
        } catch (UnsupportedOperationException e) {
            return false;
        }
    }

    @NextMajorVersion("`roundEnv.getRootElements()` should be removed in Micronaut 4. " +
        "It should not be possible to process elements without at least one annotation present and this call breaks that assumption")
    @Override
    public boolean process(Set<? extends TypeElement> annotations, RoundEnvironment roundEnv) {
        return ProcessorOptionsSystemProperties.process(processingEnv.getElementUtils(), this, roundEnv.processingOver(), () -> processRound(annotations, roundEnv));
    }

    private boolean processRound(Set<? extends TypeElement> annotations, RoundEnvironment roundEnv) {
        javaVisitorContext.newRound();
        List<AbstractBeanDefinitionBuilder> visitedBeans = List.of();
        List<AbstractBeanDefinitionBuilder> compilationBeans = List.of();
        if (loadedVisitors != null && !loadedVisitors.isEmpty() && !processingGeneratedAnnotation(annotations)) {

            TypeElement groovyObjectTypeElement = elementUtils.getTypeElement("groovy.lang.GroovyObject");
            TypeMirror groovyObjectType = groovyObjectTypeElement != null ? groovyObjectTypeElement.asType() : null;
            Predicate<TypeElement> notGroovyObject = typeElement -> groovyObjectType == null || !typeUtils.isAssignable(typeElement.asType(), groovyObjectType);
            Predicate<TypeElement> visitable = notGroovyObject.and(typeElement -> !isGenerated(typeElement));

            var elements = new LinkedHashSet<TypeElement>();

            for (TypeElement annotation : annotations) {
                if (annotation.getKind() != ElementKind.ANNOTATION_TYPE) {
                    // an annotation the compiler could not resolve arrives here as a plain class; asking
                    // the round for its annotated elements would throw and mask the real compile error
                    continue;
                }
                modelUtils.resolveTypeElements(
                    roundEnv.getElementsAnnotatedWith(annotation)
                ).filter(visitable).forEach(elements::add);
            }

            modelUtils.resolveTypeElements(
                roundEnv.getRootElements()
            ).filter(visitable).forEach(elements::add);

            for (Object nativeType : postponedTypes.values()) {
                if (nativeType instanceof Element element) {
                    AbstractAnnotationMetadataBuilder.CachedAnnotationMetadata cachedAnnotationMetadata = javaVisitorContext.getAnnotationMetadataBuilder().lookupOrBuildForType(element);
                    if (!cachedAnnotationMetadata.wasCleared()) {
                        AbstractAnnotationMetadataBuilder.clearMutated(nativeType);
                        cachedAnnotationMetadata = javaVisitorContext.getAnnotationMetadataBuilder().lookupOrBuildForType(element);
                        javaVisitorContext.getNativeElementsHelper().cleanupForClass(nativeType);
                        cachedAnnotationMetadata.markCleared();
                    }
                }
            }
            postponedTypes.keySet().stream().map(elementUtils::getTypeElement).filter(Objects::nonNull).forEach(elements::add);
            postponedTypes.clear();

            if (!elements.isEmpty()) {

                JavaElementFactory elementFactory = javaVisitorContext.getElementFactory();
                JavaElementAnnotationMetadataFactory elementAnnotationMetadataFactory = javaVisitorContext.getElementAnnotationMetadataFactory();

                // The visitor X with a higher priority should process elements of A before
                // the visitor Y which is processing elements of B but also using elements A

                // Micronaut Data use-case: EntityMapper with a higher priority needs to process entities first
                // before RepositoryMapper is going to process repositories and read entities

                List<JavaClassElement> javaClassElements = elements.stream()
                    .map(typeElement -> elementFactory.newSourceClassElement(typeElement, elementAnnotationMetadataFactory))
                    .collect(Collectors.toCollection(() -> new ArrayList<>(elements.size())));
                // Imported elements can be discovered more than once: by several importing types, or by a
                // type that is itself already part of this round. Visiting the same class twice would
                // generate the same metadata twice, so only the newly discovered ones are added.
                var visitedClassNames = javaClassElements.stream()
                    .map(ClassElement::getName)
                    .collect(Collectors.toCollection(HashSet::new));
                for (JavaClassElement javaClassElement : new ArrayList<>(javaClassElements)) {
                    try {
                        for (ClassElement importedElement : VisitorUtils.collectImportedElements(javaClassElement, javaVisitorContext)) {
                            if (importedElement instanceof JavaClassElement importedClassElement && visitedClassNames.add(importedElement.getName())) {
                                javaClassElements.add(importedClassElement);
                            }
                        }
                    } catch (PostponeToNextRoundException e) {
                        javaClassElements.remove(javaClassElement);
                        postponeElement(javaClassElement, e.getNativeErrorElement(), e);
                    } catch (ElementPostponedToNextRoundException e) {
                        javaClassElements.remove(javaClassElement);
                        Element element = PostponeToNextRoundException.resolvedFailedElement(e.getOriginatingElement());
                        postponeElement(javaClassElement, element, e);
                    }
                }

                for (LoadedVisitor loadedVisitor : loadedVisitors) {
                    for (JavaClassElement javaClassElement : javaClassElements) {
                        try {
                            if (loadedVisitor.matchesClass(javaClassElement)
                                && (loadedVisitor.visitsGeneratedForPython() || !isGeneratedForPython(javaClassElement))) {
                                visitClass(loadedVisitor, javaClassElement);
                            }
                        } catch (ProcessingException e) {
                            var originatingElement = (JavaNativeElement) e.getOriginatingElement();
                            if (originatingElement == null) {
                                originatingElement = javaClassElement.getNativeType();
                            }
                            error(originatingElement.element(), e.getMessage());
                        } catch (PostponeToNextRoundException e) {
                            postponeElement(javaClassElement, e.getNativeErrorElement(), e);
                        } catch (ElementPostponedToNextRoundException e) {
                            Element element = PostponeToNextRoundException.resolvedFailedElement(e.getOriginatingElement());
                            postponeElement(javaClassElement, element, e);
                        }
                    }
                }
            }

            if (!roundEnv.processingOver()) {
                // nothing generated in the final round is processed, so it is not a round for the visitors
                finishVisitors("the round", TypeElementVisitor::finishRound);
            } else {
                // every round is over: the beans registered now are written below, in the final round, as files that
                // follow from the whole compilation. They are kept apart from the beans of the types postponed to
                // this round, and from the ones registered in finish, which may follow from a single class
                visitedBeans = javaVisitorContext.getBeanElementBuilders();
                classWriterOutputVisitor.finalRound();
                javaVisitorContext.finalRound();
                javaVisitorContext.setWholeCompilation(true);
                finishVisitors("the compilation", TypeElementVisitor::finishCompilation);
                javaVisitorContext.setWholeCompilation(false);
                compilationBeans = javaVisitorContext.getBeanElementBuilders();
            }

            for (LoadedVisitor loadedVisitor : loadedVisitors) {
                try {
                    loadedVisitor.getVisitor().finish(javaVisitorContext);
                } catch (Throwable e) {
                    var stackTraceWriter = new StringWriter();
                    e.printStackTrace(new PrintWriter(stackTraceWriter));

                    error("Error finalizing type visitor [%s]: %s\n%s",
                        loadedVisitor.getVisitor(), e.getMessage(), stackTraceWriter);
                }
            }
        }

        List<AbstractBeanDefinitionBuilder> beanDefinitionBuilders = javaVisitorContext.getBeanElementBuilders();
        if (roundEnv.processingOver()) {
            // in the order they were registered, which numbers the ones that would get the same name
            var beanDefinitionBuilderFactory = new DefaultElementBeanDefinitionBuilderFactory(javaVisitorContext);
            writeFinalRoundBeans(visitedBeans, beanDefinitionBuilderFactory, false);
            writeFinalRoundBeans(compilationBeans, beanDefinitionBuilderFactory, true);
            writeFinalRoundBeans(beanDefinitionBuilders, beanDefinitionBuilderFactory, false);
            javaVisitorContext.finish();
        } else {
            if (!postponedTypes.isEmpty()) {
                removeBeansOfPostponedTypes(beanDefinitionBuilders);
            }
            writeRoundBeans(beanDefinitionBuilders);
        }
        return false;
    }

    /**
     * Writes the beans registered during a round that is not the final one, numbered in the round.
     *
     * @param beanDefinitionBuilders The beans
     */
    private void writeRoundBeans(List<AbstractBeanDefinitionBuilder> beanDefinitionBuilders) {
        if (beanDefinitionBuilders.isEmpty()) {
            return;
        }
        var beanDefinitionBuilderFactory = new DefaultElementBeanDefinitionBuilderFactory(javaVisitorContext);
        try {
            for (OutputObjectDef outputObjectDef : AbstractBeanDefinitionBuilder.buildRound(beanDefinitionBuilders, beanDefinitionBuilderFactory, beanNameCounts)) {
                write(outputObjectDef, javaVisitorContext);
            }
        } catch (Exception e) {
            failWritingBeans(e);
        }
    }

    /**
     * Writes beans registered during the final round, numbered after the beans of every round.
     *
     * <p>Gradle tracks a file by a single top level type, so a bean that follows from several of them is written as
     * following from the whole compilation as well: written with the first one only, it would not be written again
     * when another one changes. Everything written for the bean follows from the same elements, since the beans a
     * factory registered for another class produces follow from the factory, and from the class it is registered
     * for.</p>
     *
     * @param beanDefinitionBuilders       The beans
     * @param beanDefinitionBuilderFactory The factory, the same for every bean of the round, since it numbers the
     *                                     beans the factories produce
     * @param wholeCompilation             Whether the beans follow from the whole compilation, whatever their
     *                                     originating elements
     */
    private void writeFinalRoundBeans(List<AbstractBeanDefinitionBuilder> beanDefinitionBuilders,
                                      DefaultElementBeanDefinitionBuilderFactory beanDefinitionBuilderFactory,
                                      boolean wholeCompilation) {
        try {
            for (AbstractBeanDefinitionBuilder beanDefinitionBuilder : beanDefinitionBuilders) {
                List<OutputObjectDef> outputObjectDefs = AbstractBeanDefinitionBuilder.build(List.of(beanDefinitionBuilder), beanDefinitionBuilderFactory, beanNameCounts);
                Collection<io.micronaut.inject.ast.Element> typeOriginatingElements = findOriginatingElementOfEachType(outputObjectDefs);
                classWriterOutputVisitor.setWholeCompilation(wholeCompilation || typeOriginatingElements.size() > 1);
                for (OutputObjectDef outputObjectDef : outputObjectDefs) {
                    // its own elements stay first
                    OriginatingElements originatingElements = OriginatingElements.of(outputObjectDef.originatingElements().getOriginatingElements());
                    typeOriginatingElements.forEach(originatingElements::addOriginatingElement);
                    write(new OutputObjectDef(outputObjectDef.objectDef(), outputObjectDef.serviceClass(), originatingElements), javaVisitorContext);
                }
            }
        } catch (Exception e) {
            failWritingBeans(e);
        } finally {
            classWriterOutputVisitor.setWholeCompilation(false);
        }
    }

    private void failWritingBeans(Exception e) {
        // raise a compile error
        String message = e.getMessage();
        error("Unexpected error: %s", message != null ? message : e.getClass().getSimpleName());
    }

    /**
     * Finds the top level types the definitions follow from. One element stands for each of them, since a factory may
     * have many producer methods, and files are tracked by top level type.
     *
     * @param outputObjectDefs The definitions
     * @return The first originating element of each top level type
     */
    private Collection<io.micronaut.inject.ast.Element> findOriginatingElementOfEachType(List<OutputObjectDef> outputObjectDefs) {
        var elementsByType = new LinkedHashMap<TypeElement, io.micronaut.inject.ast.Element>();
        for (OutputObjectDef outputObjectDef : outputObjectDefs) {
            for (io.micronaut.inject.ast.Element element : outputObjectDef.originatingElements().getOriginatingElements()) {
                if (element.getNativeType() instanceof JavaNativeElement nativeElement) {
                    elementsByType.putIfAbsent(elementUtils.getOutermostTypeElement(nativeElement.element()), element);
                }
            }
        }
        return elementsByType.values();
    }

    /**
     * Calls {@link TypeElementVisitor#finishRound(VisitorContext)} or
     * {@link TypeElementVisitor#finishCompilation(VisitorContext)} on every visitor, reporting what fails as a
     * compilation error.
     *
     * @param what     What is finished, for the error message
     * @param callback The callback to call
     */
    private void finishVisitors(String what, BiConsumer<TypeElementVisitor<?, ?>, VisitorContext> callback) {
        for (LoadedVisitor loadedVisitor : loadedVisitors) {
            try {
                callback.accept(loadedVisitor.getVisitor(), javaVisitorContext);
            } catch (ProcessingException e) {
                var originatingElement = (JavaNativeElement) e.getOriginatingElement();
                error(originatingElement == null ? null : originatingElement.element(), "%s", e.getMessage());
            } catch (Throwable e) {
                var stackTraceWriter = new StringWriter();
                e.printStackTrace(new PrintWriter(stackTraceWriter));

                error("Error finishing %s of type visitor [%s]: %s\n%s",
                    what, loadedVisitor.getVisitor(), e.getMessage(), stackTraceWriter);
            }
        }
    }

    /**
     * Drops the associated beans added while visiting a type that was then postponed. The type is visited again in
     * the next round and adds its beans again there, so building them in this round as well would give each of them
     * two definitions, or the same name twice.
     *
     * @param beanDefinitionBuilders The associated beans added in this round
     */
    private void removeBeansOfPostponedTypes(List<AbstractBeanDefinitionBuilder> beanDefinitionBuilders) {
        beanDefinitionBuilders.removeIf(beanDefinitionBuilder -> {
            io.micronaut.inject.ast.Element originatingElement = beanDefinitionBuilder.getOriginatingElement();
            // an associated bean is added to a visited class or to one of its methods
            ClassElement visitedType = originatingElement instanceof MemberElement memberElement ? memberElement.getOwningType() : (ClassElement) originatingElement;
            return postponedTypes.containsKey(visitedType.getCanonicalName());
        });
    }

    private <T extends Throwable> void postponeElement(JavaClassElement javaClassElement, Element originalElement, T e) throws T {
        if (originalElement == null) {
            // should never happen.
            throw e;
        }
        postponedTypes.put(javaClassElement.getCanonicalName(), originalElement);
    }

    /**
     * Whether the class was generated by Micronaut, a bean definition, an introspection or a type hierarchy record:
     * javac hands the classes written in a round to the next one as root elements, and a visitor of every class, or
     * one matching an annotation the generated class carries, would otherwise visit them as classes of the
     * application, and record or introspect what Micronaut generated for them, round after round. The KSP and Groovy
     * visitors skip such classes as well. The annotation is checked as declared on the class itself, without building
     * its metadata.
     *
     * @param typeElement The type element
     * @return Whether the class was generated by Micronaut
     */
    private static boolean isGenerated(TypeElement typeElement) {
        for (AnnotationMirror annotationMirror : typeElement.getAnnotationMirrors()) {
            if (annotationMirror.getAnnotationType().asElement() instanceof TypeElement annotationType
                && annotationType.getQualifiedName().contentEquals(GENERATED_ANNOTATION)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Whether the class is the Java class the Python compiler generated for a Python class or module.
     * The Python compiler ran every visitor on the Python class earlier in the same compilation, and the
     * generated class carries the runtime annotations of the Python class that reflection-based
     * frameworks read ({@code micronaut.introspection.allowReflection}, {@code @AllowsReflection}): a
     * visitor selected by one of those annotations would visit the class a second time and write its
     * output twice. Only the visitors of every class still visit it, for what the Python compiler added
     * to the generated class itself ({@code @Introspected} for validation), unless they skip them,
     * see {@link LoadedVisitor#visitsGeneratedForPython()}. The annotation is checked as
     * declared, since it is inherited by the Java subclasses of a Python class, which are visited.
     *
     * @param classElement The class element
     * @return Whether the class was generated by the Python compiler
     */
    private static boolean isGeneratedForPython(JavaClassElement classElement) {
        for (String annotation : PYTHON_GENERATED_ANNOTATIONS) {
            if (classElement.hasDeclaredAnnotation(annotation)) {
                return true;
            }
        }
        return false;
    }

    private void visitClass(LoadedVisitor visitor, JavaClassElement classElement) {
        TypeElementQuery query = visitor.getVisitor().query();

        try {
            javaVisitorContext.setVisitUnresolvedInterfaces(query.visitsUnresolvedInterfaces());

            visitor.getVisitor().visitClass(classElement, javaVisitorContext);

            if (query.includesConstructors()) {
                for (ConstructorElement constructorElement : classElement.getSourceEnclosedElements(ElementQuery.CONSTRUCTORS)) {
                    visitConstructor(visitor, constructorElement);
                }
            }
            boolean includesFields = query.includesFields() || query.includesEnumConstants();
            boolean includesMethods = query.includesMethods();
            List<? extends MemberElement> elements;
            if (includesMethods && includesFields) {
                elements = classElement.getSourceEnclosedElements(ElementQuery.ALL_FIELD_AND_METHODS);
            } else if (includesMethods) {
                elements = classElement.getSourceEnclosedElements(ElementQuery.ALL_METHODS);
            } else if (includesFields) {
                elements = classElement.getSourceEnclosedElements(ElementQuery.ALL_FIELDS);
            } else {
                elements = List.of();
            }
            for (MemberElement memberElement : elements) {
                if (memberElement instanceof EnumConstantElement enumConstantElement) {
                    if (query.includesEnumConstants()) {
                        visitEnumConstant(visitor, enumConstantElement);
                    }
                } else if (memberElement instanceof FieldElement fieldElement) {
                    if (query.includesFields()) {
                        visitField(visitor, fieldElement);
                    }
                } else if (memberElement instanceof MethodElement methodElement) {
                    if (includesMethods) {
                        visitMethod(visitor, methodElement);
                    }
                } else {
                    throw new IllegalStateException("Unknown element: " + memberElement);
                }
            }
        } finally {
            javaVisitorContext.setVisitUnresolvedInterfaces(false);
        }
    }

    private void visitConstructor(LoadedVisitor visitor, ConstructorElement constructorElement) {
        if (visitor.matchesElement(constructorElement)) {
            visitor.getVisitor().visitConstructor(constructorElement, javaVisitorContext);
        }
    }

    private void visitMethod(LoadedVisitor visitor, MethodElement methodElement) {
        if (visitor.matchesElement(methodElement)) {
            visitor.getVisitor().visitMethod(methodElement, javaVisitorContext);
        }
    }

    private void visitEnumConstant(LoadedVisitor visitor, EnumConstantElement enumConstantElement) {
        if (visitor.matchesElement(enumConstantElement)) {
            visitor.getVisitor().visitEnumConstant(enumConstantElement, javaVisitorContext);
        }
    }

    private void visitField(LoadedVisitor visitor, FieldElement fieldElement) {
        if (visitor.matchesElement(fieldElement)) {
            visitor.getVisitor().visitField(fieldElement, javaVisitorContext);
        }
    }

    /**
     * Discovers the {@link TypeElementVisitor} instances that are available.
     *
     * @return A collection of type element visitors.
     */
    protected synchronized Collection<? extends TypeElementVisitor<?, ?>> findTypeElementVisitors() {
        if (typeElementVisitors == null) {
            reportWarnings();
            typeElementVisitors = findCoreTypeElementVisitors(null);
        }
        return typeElementVisitors;
    }

    private void reportWarnings() {
        for (String visitorWarning : VISITOR_WARNINGS) {
            warning(visitorWarning);
        }
    }

    private static Collection<? extends TypeElementVisitor<?, ?>> findCoreTypeElementVisitors(@Nullable Set<String> warnings) {
        ClassLoader classLoader = TypeElementVisitorProcessor.class.getClassLoader();
        if (Boolean.getBoolean(VisitorContext.MICRONAUT_PROCESSING_USE_CONTEXT_CLASSLOADER)) {
            ClassLoader contextClassLoader = Thread.currentThread().getContextClassLoader();
            if (contextClassLoader != null) {
                classLoader = contextClassLoader;
            }
        }
        return loadTypeElementVisitors(classLoader, warnings)
            .stream()
            .filter(visitor -> {
                if (!visitor.isEnabled()) {
                    return false;
                }

                final Requires requires;
                try {
                    requires = visitor.getClass().getAnnotation(Requires.class);
                } catch (UnsupportedOperationException e) {
                    // Crema can throw UnsupportedOperationException for runtime annotation lookup; ignore @Requires checks in that case.
                    return true;
                }
                if (requires != null) {
                    final Requires.Sdk sdk = requires.sdk();
                    if (sdk == Requires.Sdk.MICRONAUT) {
                        final String version = requires.version();
                        if (StringUtils.isNotEmpty(version) && !VersionUtils.isAtLeastMicronautVersion(version)) {
                            try {
                                if (warnings != null) {
                                    warnings.add("TypeElementVisitor [" + visitor.getClass().getName() + "] will be ignored because Micronaut version [" + VersionUtils.MICRONAUT_VERSION + "] must be at least " + version);
                                }
                                return false;
                            } catch (IllegalArgumentException e) {
                                // shouldn't happen, thrown when invalid version encountered
                            }
                        }
                    }
                }
                return true;
            })
            // remove duplicate classes, preserving encounter order via LinkedHashMap
            .collect(Collectors.toMap(Object::getClass, v -> v, (a, b) -> a, LinkedHashMap::new)).values();
    }

    @SuppressWarnings("unchecked")
    private static List<TypeElementVisitor<?, ?>> loadTypeElementVisitors(ClassLoader classLoader, @Nullable Set<String> warnings) {
        List<TypeElementVisitor<?, ?>> visitors = (List) SoftServiceLoader.load(TypeElementVisitor.class, classLoader)
            .disableFork()
            .collectAll();
        if (!visitors.isEmpty()) {
            return visitors;
        }
        visitors = new ArrayList<>();
        Iterator<ServiceLoader.Provider<TypeElementVisitor>> it = ServiceLoader.load(TypeElementVisitor.class, classLoader).stream().iterator();
        while (it.hasNext()) {
            Class<? extends TypeElementVisitor> type = null;
            try {
                ServiceLoader.Provider<TypeElementVisitor> provider = it.next();
                type = provider.type();
                visitors.add(provider.get());
            } catch (Throwable e) {
                if (e instanceof VirtualMachineError virtualMachineError) {
                    throw virtualMachineError;
                } else {
                    if (warnings != null) {
                        warnings.add("Error loading TypeElementVisitor " + (type != null ? type.getSimpleName() : "") + ": " + e.getMessage());
                    }
                }
            }
        }
        return visitors;
    }
}

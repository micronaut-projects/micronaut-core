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
package io.micronaut.inject.annotation;

import io.micronaut.context.annotation.AliasFor;
import io.micronaut.context.annotation.Aliases;
import io.micronaut.context.annotation.DefaultScope;
import io.micronaut.context.annotation.NonBinding;
import io.micronaut.core.annotation.AnnotatedElement;
import io.micronaut.core.annotation.AnnotationClassValue;
import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.core.annotation.AnnotationMetadataDelegate;
import io.micronaut.core.annotation.AnnotationUtil;
import io.micronaut.core.annotation.AnnotationValue;
import io.micronaut.core.annotation.AnnotationValueBuilder;
import io.micronaut.core.annotation.InstantiatedMember;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.annotation.Retainable;
import org.jspecify.annotations.Nullable;
import io.micronaut.core.expressions.EvaluatedExpressionReference;
import io.micronaut.core.io.service.SoftServiceLoader;
import io.micronaut.core.io.service.ServiceDefinition;
import io.micronaut.core.naming.NameUtils;
import io.micronaut.core.util.CollectionUtils;
import io.micronaut.core.util.StringUtils;
import io.micronaut.inject.utils.CompilationState;
import io.micronaut.inject.visitor.VisitorContext;

import java.lang.annotation.Annotation;
import java.lang.annotation.RetentionPolicy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static io.micronaut.expressions.EvaluatedExpressionConstants.EXPRESSION_PATTERN;

/**
 * An abstract implementation that builds {@link AnnotationMetadata}.
 *
 * @param <T> The element type
 * @param <A> The annotation type
 * @author Graeme Rocher
 * @since 1.0
 */
@Internal
public abstract class AbstractAnnotationMetadataBuilder<T, A> {


    /**
     * Names of annotations that should produce deprecation warnings.
     * The key in the map is the deprecated annotation the value the replacement.
     */
    @Nullable
    protected static final AnnotatedElementValidator ELEMENT_VALIDATOR;
    private static final String RETAINABLE = Retainable.class.getName();
    private static final Map<String, String> DEPRECATED_ANNOTATION_NAMES = Collections.emptyMap();
    private static final Map<String, List<AnnotationMapper<?>>> ANNOTATION_MAPPERS = new HashMap<>(10);
    private static final Map<String, List<AnnotationTransformer<?>>> ANNOTATION_TRANSFORMERS = new HashMap<>(5);
    private static final Map<String, List<AnnotationRemapper>> ANNOTATION_REMAPPERS = new HashMap<>(5);
    private static final List<AnnotationRemapper> ALL_ANNOTATION_REMAPPERS = new ArrayList<>(5);
    private static final Pattern EXPRESSION_COMPILED_PATTERN = Pattern.compile(EXPRESSION_PATTERN);
    private static final CompilationState<Mutations> MUTATIONS = new CompilationState<>(Mutations::new);
    private static final CompilationState<Map<String, Map<CharSequence, Object>>> ANNOTATION_DEFAULTS = new CompilationState<>(() -> new HashMap<>(20));
    /**
     * The annotation types whose members' declared annotations are being read for an {@link InstantiatedMember}
     * (see {@link #buildMemberMetadata(String, Object)}). Reading them reads an occurrence of an annotation type
     * found there, which reads its own members in turn, so two annotation types whose members are annotated with
     * each other would otherwise read each other without end. The members of a type that is already being read
     * are not read again: the occurrence they belong to is nested in a member's metadata, which nothing resolves by.
     */
    private static final CompilationState<Set<String>> READING_MEMBERS = new CompilationState<>(() -> new HashSet<>(4));
    private static final String ALIAS_FOR_MEMBER = "member";

    static {
        ClassLoader classLoader = resolveServiceClassLoader();

        for (AnnotationMapper<?> mapper : loadServices(AnnotationMapper.class, classLoader)) {
            try {
                String name = null;
                if (mapper instanceof TypedAnnotationMapper<?> typedAnnotationMapper) {
                    name = typedAnnotationMapper.annotationType().getName();
                } else if (mapper instanceof NamedAnnotationMapper namedAnnotationMapper) {
                    name = namedAnnotationMapper.getName();
                }
                if (StringUtils.isNotEmpty(name)) {
                    ANNOTATION_MAPPERS.computeIfAbsent(name, s -> new ArrayList<>(2)).add(mapper);
                }
            } catch (Throwable e) {
                // mapper, missing dependencies, continue
            }
        }

        for (AnnotationTransformer<?> transformer : loadServices(AnnotationTransformer.class, classLoader)) {
            try {
                String name = null;
                if (transformer instanceof TypedAnnotationTransformer<?> typedAnnotationTransformer) {
                    name = typedAnnotationTransformer.annotationType().getName();
                } else if (transformer instanceof NamedAnnotationTransformer namedAnnotationTransformer) {
                    name = namedAnnotationTransformer.getName();
                }
                if (StringUtils.isNotEmpty(name)) {
                    ANNOTATION_TRANSFORMERS.computeIfAbsent(name, s -> new ArrayList<>(2)).add(transformer);
                }
            } catch (Throwable e) {
                // mapper, missing dependencies, continue
            }
        }

        for (AnnotationRemapper mapper : loadServices(AnnotationRemapper.class, classLoader)) {
            try {
                String name = mapper.getPackageName();
                if (name.equals(AnnotationRemapper.ALL_PACKAGES)) {
                    ALL_ANNOTATION_REMAPPERS.add(mapper);
                } else if (StringUtils.isNotEmpty(name)) {
                    ANNOTATION_REMAPPERS.computeIfAbsent(name, s -> new ArrayList<>(2)).add(mapper);
                }
            } catch (Throwable e) {
                // mapper, missing dependencies, continue
            }
        }
        ELEMENT_VALIDATOR = loadFirstService(AnnotatedElementValidator.class, classLoader).orElse(null);
    }

    private boolean validating = true;
    private final Set<T> erroneousElements = new HashSet<>();

    /**
     * The annotation types seen with their native element during the processing, by annotation name. The
     * fallback for {@link #getAnnotationMirror(String)} when an implementation cannot resolve an annotation type
     * from its name alone, so that aliases can be derived again for an annotation the tree already holds.
     *
     * <p>The entries are native elements of the session that produced them, so an implementation whose builder
     * outlives a processing round has to clear them at that boundary with
     * {@link #clearProcessedAnnotationTypes()}.</p>
     */
    private final Map<String, T> processedAnnotationTypes = new HashMap<>();
    /**
     * Whether the stereotypes of an annotation type, computed for an occurrence nested in a member or in a
     * repeatable container, retain anything, so that the annotations that do not are not computed again.
     */
    private final Map<String, Boolean> retainingAnnotationTypes = new HashMap<>();
    /**
     * Whether an annotation set as a stereotype without stereotypes of its own retains anything once processed as an
     * occurrence, so that the annotations that do not are not processed again.
     */
    private final Map<String, Boolean> retainingOccurrences = new HashMap<>();

    /**
     * Default constructor.
     */
    protected AbstractAnnotationMetadataBuilder() {

    }

    private static ClassLoader resolveServiceClassLoader() {
        if (Boolean.getBoolean(VisitorContext.MICRONAUT_PROCESSING_USE_CONTEXT_CLASSLOADER)) {
            ClassLoader contextClassLoader = Thread.currentThread().getContextClassLoader();
            if (contextClassLoader != null) {
                return contextClassLoader;
            }
        }
        return AbstractAnnotationMetadataBuilder.class.getClassLoader();
    }

    private static <S> List<S> loadServices(Class<S> serviceType, ClassLoader classLoader) {
        List<S> services = SoftServiceLoader.load(serviceType, classLoader)
            .disableFork()
            .collectAll();
        if (!services.isEmpty()) {
            return services;
        }
        services = new ArrayList<>();
        Iterator<ServiceLoader.Provider<S>> it = ServiceLoader.load(serviceType, classLoader).stream().iterator();
        while (it.hasNext()) {
            try {
                services.add(it.next().get());
            } catch (Throwable e) {
                if (e instanceof VirtualMachineError virtualMachineError) {
                    throw virtualMachineError;
                }
            }
        }
        return services;
    }

    private static <S> Optional<S> loadFirstService(Class<S> serviceType, ClassLoader classLoader) {
        for (ServiceDefinition<S> definition : SoftServiceLoader.load(serviceType, classLoader).disableFork()) {
            try {
                if (definition.isPresent()) {
                    return Optional.of(definition.load());
                }
            } catch (Throwable e) {
                if (e instanceof VirtualMachineError virtualMachineError) {
                    throw virtualMachineError;
                }
            }
        }
        Iterator<ServiceLoader.Provider<S>> it = ServiceLoader.load(serviceType, classLoader).stream().iterator();
        while (it.hasNext()) {
            try {
                return Optional.of(it.next().get());
            } catch (Throwable e) {
                if (e instanceof VirtualMachineError virtualMachineError) {
                    throw virtualMachineError;
                }
            }
        }
        return Optional.empty();
    }

    @SuppressWarnings("java:S1872")
    private AnnotationMetadata metadataForError(RuntimeException e) {
        if ("org.eclipse.jdt.internal.compiler.problem.AbortCompilation".equals(e.getClass().getName())) {
            // workaround for a bug in the Eclipse APT implementation. See bug 541466 on their Bugzilla.
            return AnnotationMetadata.EMPTY_METADATA;
        } else {
            throw e;
        }
    }

    /**
     * Builds an annotation value for the given annotation type name.
     *
     * @param annotationName The annotation name
     * @return The built annotation value, if the annotation type can be resolved
     */
    public final Optional<io.micronaut.core.annotation.AnnotationValue<?>> buildAnnotation(String annotationName) {
        return getAnnotationMirror(annotationName).map(annotationType -> {
            RetentionPolicy retentionPolicy = getRetentionPolicy(annotationType);

            Map<CharSequence, Object> defaultValues = getCachedAnnotationDefaults(annotationName, annotationType);
            AnnotationValue<Annotation> annotationValue = new AnnotationValue<>(annotationName, Map.of(), defaultValues, retentionPolicy);
            List<AnnotationValue<?>> stereotypes =
                extractStereotypes(new ProcessingContext(getVisitorContext()), new ProcessedAnnotation(annotationType, annotationValue))
                    .stream().map(pa -> pa.annotationValue)
                    .collect(Collectors.toUnmodifiableList());
            return new AnnotationValue<>(annotationName, Map.of(), defaultValues, retentionPolicy, stereotypes);
        });
    }

    /**
     * Resolves the default values declared by the given annotation type.
     *
     * @param annotationName The annotation type name
     * @return The default values, or an empty map if the annotation type cannot be resolved
     * @since 5.1.0
     */
    public final Map<CharSequence, Object> getAnnotationDefaultValues(String annotationName) {
        return getAnnotationMirror(annotationName)
            .map(annotationType -> getAnnotationDefaultValues(annotationName, annotationType))
            .orElse(Collections.emptyMap());
    }

    /**
     * Resolves the default values declared by the given annotation type, including empty string defaults.
     *
     * @param annotationName The annotation type name
     * @param annotationType The native annotation type
     * @return The default values by member name, in declaration order; empty when the type declares none
     * @since 5.3.0
     */
    public final Map<CharSequence, Object> getAnnotationDefaultValues(String annotationName, T annotationType) {
        Map<? extends T, ?> annotationDefaultValues = readAnnotationDefaultValues(annotationName, annotationType, true);
        Map<CharSequence, Object> defaultValues = getAnnotationDefaults(
            annotationType,
            annotationName,
            annotationDefaultValues,
            new HashMap<>()
        );
        if (defaultValues == null || defaultValues.isEmpty()) {
            return Collections.emptyMap();
        }
        return Collections.unmodifiableMap(defaultValues);
    }

    /**
     * Build only metadata for declared annotations.
     *
     * @param element The element
     * @return The {@link AnnotationMetadata}
     */
    public AnnotationMetadata buildDeclared(T element) {
        MutableAnnotationMetadata annotationMetadata = new MutableAnnotationMetadata();
        try {
            AnnotationMetadata metadata = buildInternalMulti(
                    Collections.emptyList(),
                    element,
                    annotationMetadata, true, true
            );
            if (metadata.isEmpty()) {
                return AnnotationMetadata.EMPTY_METADATA;
            }
            return metadata;
        } catch (RuntimeException e) {
            return metadataForError(e);
        }
    }

    /**
     * Build the metadata for the given parameter element read through the type that declares its method. The
     * metadata is shared by every type the method is read through: a parameter of an inherited method is the same
     * parameter whether it is read through the declaring class or through a subclass, so a mutation made through
     * the declaring class is visible through every subclass.
     *
     * @param declaringType    The type declaring the method
     * @param methodElement    The method element
     * @param parameterElement The parameter element
     * @return The {@link AnnotationMetadata}
     * @see #lookupOrBuildForParameter(Object, Object, Object, Object)
     */
    public CachedAnnotationMetadata lookupOrBuildForParameter(T declaringType, T methodElement, T parameterElement) {
        return lookupOrBuild(new Key3<>(declaringType, methodElement, parameterElement), parameterElement);
    }

    /**
     * Build the metadata for the given parameter element read through the given owning type. A mutation made
     * through the type declaring the method is shared, as with
     * {@link #lookupOrBuildForParameter(Object, Object, Object)}, and is visible through every type the method is
     * read through. A mutation made through a subclass belongs to that subclass only: a visitor annotating the
     * parameters of one bean must not annotate the same inherited parameter read through another subclass, nor
     * through the declaring type. Once the owning type holds such a mutation, the parameter read or mutated
     * through the owning type uses it, and a later mutation made through the declaring type is no longer seen
     * through that owning type.
     *
     * @param owningType       The type the method is read through
     * @param declaringType    The type declaring the method
     * @param methodElement    The method element
     * @param parameterElement The parameter element
     * @return The {@link AnnotationMetadata}
     * @since 5.3.0
     */
    public CachedAnnotationMetadata lookupOrBuildForParameter(T owningType, T declaringType, T methodElement, T parameterElement) {
        if (owningType.equals(declaringType)) {
            return lookupOrBuild(new Key3<>(declaringType, methodElement, parameterElement), parameterElement);
        }
        return lookupOrBuildForOwner(
            new Key3<>(declaringType, methodElement, parameterElement),
            new OwnerKey3<>(owningType, methodElement, parameterElement),
            parameterElement,
            true
        );
    }

    /**
     * Build the metadata for the given element.
     *
     * @param typeElement The element
     * @return The {@link AnnotationMetadata}
     */
    public CachedAnnotationMetadata lookupOrBuildForType(T typeElement) {
        return lookupOrBuild(getTypeCacheKey(typeElement), typeElement);
    }

    /**
     * The cache key under which the metadata of a type is stored, the key the element annotation metadata
     * factory of the implementation uses for a class, so that a lookup by the native type finds the metadata a
     * visitor mutated through the class element. The default is the type itself.
     *
     * @param typeElement The type
     * @return The cache key
     * @since 5.3.0
     */
    protected Object getTypeCacheKey(T typeElement) {
        return typeElement;
    }

    /**
     * The key under which a mutation of the metadata cached under the given cache key is also recorded, so that
     * the declaration looked up again in a later processing round, under a cache key of that round, finds the
     * metadata a visitor mutated in an earlier round. Only mutated metadata is recorded under it; metadata merely
     * built stays under the cache key of its round.
     *
     * <p>An implementation whose cache keys identify a declaration in every round of a compilation need not
     * override this. One whose cache keys hold objects of a round answers a key that identifies the same
     * declaration in every round of the compilation, and only of that compilation, or {@code null} for an element
     * that has no such identity.</p>
     *
     * @param cacheKey The cache key
     * @return The key the mutation is recorded under, or {@code null} for no record beyond the cache key
     * @since 5.3.0
     */
    @Nullable
    protected Object getMutationKey(Object cacheKey) {
        return null;
    }

    @Nullable
    private CachedAnnotationMetadata findMutated(Object key) {
        Mutations mutations = MUTATIONS.get();
        CachedAnnotationMetadata cachedAnnotationMetadata = mutations.metadata.get(key);
        if (cachedAnnotationMetadata != null || !mutations.anyRecorded) {
            return cachedAnnotationMetadata;
        }
        return findRecordedMutation(key, getMutationKey(key));
    }

    @Nullable
    private CachedAnnotationMetadata findRecordedMutation(Object key, @Nullable Object mutationKey) {
        if (mutationKey == null) {
            return null;
        }
        Map<Object, CachedAnnotationMetadata> mutated = MUTATIONS.get().metadata;
        CachedAnnotationMetadata recorded = mutated.get(mutationKey);
        if (recorded != null) {
            mutated.put(key, recorded);
        }
        return recorded;
    }

    /**
     * Build the metadata for the given method element excluding any class metadata.
     *
     * @param owningType The owningType
     * @param element    The element
     * @return The {@link CachedAnnotationMetadata}
     */
    public CachedAnnotationMetadata lookupOrBuildForMethod(T owningType, T element) {
        return lookupOrBuild(new Key2<>(owningType, element), element);
    }

    /**
     * Build the metadata for the given field element excluding any class metadata. The metadata is keyed by the
     * type that <em>declares</em> the field, not by the type the field is reached through: an inherited field is
     * the same field whether it is read through the declaring class or through a subclass, so a mutation made
     * through one must be visible through the other.
     *
     * @param declaringType The type declaring the field
     * @param element       The element
     * @return The {@link CachedAnnotationMetadata}
     */
    public CachedAnnotationMetadata lookupOrBuildForField(T declaringType, T element) {
        return lookupOrBuild(new Key2<>(declaringType, element), element);
    }

    /**
     * Build the metadata for the given field element read through the given owning type, excluding any class
     * metadata. A mutation made through the type declaring the field is shared, as with
     * {@link #lookupOrBuildForField(Object, Object)}, and is visible through every type the field is read through.
     * A mutation made through a subclass belongs to that subclass only: a visitor annotating the fields of one bean
     * must not annotate the same inherited field read through another subclass, nor through the declaring type.
     * A mutation made on the field as a component of a bean property belongs to the owning type whichever type it
     * is made through: a bean property is resolved for the type it is read through, as its accessor methods are, so
     * annotating the property of a super type must not annotate the same property read through a subclass. Once
     * the owning type holds such a mutation, the field read or mutated through the owning type uses it, and a
     * later mutation made through the declaring type is no longer seen through that owning type.
     *
     * @param owningType        The type the field is read through
     * @param declaringType     The type declaring the field
     * @param element           The element
     * @param propertyComponent Whether a mutation is made on the field as a component of a bean property
     * @return The {@link CachedAnnotationMetadata}
     * @since 5.2.1
     */
    public CachedAnnotationMetadata lookupOrBuildForField(T owningType, T declaringType, T element, boolean propertyComponent) {
        return lookupOrBuildForOwner(
            new Key2<>(declaringType, element),
            new OwnerKey2<>(owningType, element),
            element,
            propertyComponent || !owningType.equals(declaringType)
        );
    }

    /**
     * Lookup or build the metadata of a member shared by the types it is read through, keeping the mutations made
     * for one owning type apart from the shared metadata.
     *
     * @param sharedKey     The cache key of the metadata shared by every owning type
     * @param ownerKey      The cache key of the metadata mutated for the owning type
     * @param element       The element
     * @param ownerMutation Whether a mutation belongs to the owning type
     * @return The {@link CachedAnnotationMetadata}
     * @see #lookupOrBuildForField(Object, Object, Object, boolean)
     * @since 5.2.1
     */
    public CachedAnnotationMetadata lookupOrBuildForOwner(Object sharedKey, Object ownerKey, T element, boolean ownerMutation) {
        return new OwnerCachedAnnotationMetadata(sharedKey, ownerKey, element, ownerMutation);
    }

    /**
     * Lookup or build new annotation metadata.
     *
     * <p>The entry is cached before the metadata is built, holding empty metadata until the build completes.
     * Building reads the annotations of the element, and a mapper, transformer or remapper of one of them may read
     * the metadata of the annotation interface or of its members, which can lead back to the element being built:
     * two annotation interfaces whose members are annotated with each other, for one. A lookup of an element whose
     * build is in progress is answered with that entry rather than starting the build over, so the metadata it
     * sees is what the build has established so far, which is nothing. The entry is dropped again when the build
     * fails, so that a later lookup builds it anew.</p>
     *
     * @param key     The cache key
     * @param element The type element
     * @return The annotation metadata
     * @since 4.0.0
     */
    public CachedAnnotationMetadata lookupOrBuild(Object key, T element) {
        Mutations mutations = MUTATIONS.get();
        CachedAnnotationMetadata cachedAnnotationMetadata = mutations.metadata.get(key);
        if (cachedAnnotationMetadata != null) {
            return cachedAnnotationMetadata;
        }
        if (mutations.anyRecorded) {
            CachedAnnotationMetadata recorded = findRecordedMutation(key, getMutationKey(key));
            if (recorded != null) {
                return recorded;
            }
        }
        DefaultCachedAnnotationMetadata building = new DefaultCachedAnnotationMetadata(AnnotationMetadata.EMPTY_METADATA, key);
        // Don't use `computeIfAbsent` as it can lead to a concurrent exception because the cache is accessed during in `buildInternal`
        mutations.metadata.put(key, building);
        try {
            building.built(buildInternal(element));
        } catch (RuntimeException e) {
            mutations.metadata.remove(key, building);
            throw e;
        }
        return building;
    }

    protected final AnnotationMetadata buildInternal(T element) {
        MutableAnnotationMetadata annotationMetadata = new MutableAnnotationMetadata();
        try {
            return buildInternalMulti(
                    Collections.emptyList(),
                    element,
                    annotationMetadata, false, false
            );
        } catch (RuntimeException e) {
            return metadataForError(e);
        }
    }

    /**
     * Get the type of the given annotation.
     *
     * @param annotationMirror The annotation
     * @return The type
     */
    protected abstract T getTypeForAnnotation(A annotationMirror);

    /**
     * Checks whether an annotation is present.
     *
     * @param element    The element
     * @param annotation The annotation type
     * @return True if the annotation is present
     */
    protected abstract boolean hasAnnotation(T element, Class<? extends Annotation> annotation);

    /**
     * Checks whether an annotation is present.
     *
     * @param element    The element
     * @param annotation The annotation type name
     * @return True if the annotation is present
     */
    protected abstract boolean hasAnnotation(T element, String annotation);

    /**
     * Checks whether any annotations are present on the given element.
     *
     * @param element The element
     * @return True if the annotation is present
     */
    protected abstract boolean hasAnnotations(T element);

    /**
     * Get the given type of the annotation.
     *
     * @param annotationMirror The annotation
     * @return The type
     */
    protected abstract String getAnnotationTypeName(A annotationMirror);

    /**
     * Get the name for the given element.
     *
     * @param element The element
     * @return The name
     */
    protected abstract String getElementName(T element);

    /**
     * Obtain the annotations for the given type. This method
     * is also responsible for unwrapping repeatable annotations.
     * <p>
     * For example, {@code @Parent(value = {@Child, @Child})} should result in the two
     * child annotations being returned from this method <b>instead</b> of the
     * parent annotation.
     *
     * @param element The type element
     * @return The annotations
     */
    protected abstract List<? extends A> getAnnotationsForType(T element);

    /**
     * Build the type hierarchy for the given element.
     *
     * @param element                The element
     * @param inheritTypeAnnotations Whether to inherit type annotations
     * @param declaredOnly           Whether to only include declared annotations
     * @return The type hierarchy
     */
    protected abstract List<T> buildHierarchy(T element, boolean inheritTypeAnnotations, boolean declaredOnly);

    /**
     * Read the given member and value, applying conversions if necessary, and place the data in the given map.
     *
     * @param originatingElement The originating element
     * @param annotationName     The annotation name
     * @param member             The member being read from
     * @param memberName         The member
     * @param annotationValue    The value
     * @param annotationValues   The values to populate
     */
    protected abstract void readAnnotationRawValues(
            T originatingElement,
            String annotationName,
            T member,
            String memberName,
            Object annotationValue,
            Map<CharSequence, Object> annotationValues);

    /**
     * Read the given member and value, applying conversions if necessary, and place the data in the given map.
     *
     * @param originatingElement The originating element
     * @param annotationName     The annotation name
     * @param member             The member being read from
     * @param memberName         The member
     * @param annotationValue    The value
     * @param annotationValues   The values to populate
     * @param resolvedDefaults   The resolved defaults
     * @since 4.3.0
     */
    protected void readAnnotationRawValues(
            T originatingElement,
            String annotationName,
            T member,
            String memberName,
            Object annotationValue,
            Map<CharSequence, Object> annotationValues,
            Map<String, Map<CharSequence, Object>> resolvedDefaults) {
        readAnnotationRawValues(originatingElement, annotationName, member, memberName, annotationValue, annotationValues);
    }

    /**
     * Validates an annotation value.
     *
     * @param originatingElement The originating element
     * @param annotationName     The annotation name
     * @param member             The member
     * @param memberName         The member name
     * @param resolvedValue      The resolved value
     */
    protected void validateAnnotationValue(T originatingElement,
                                           String annotationName,
                                           T member,
                                           String memberName,
                                           Object resolvedValue) {
        if (!validating) {
            return;
        }

        final AnnotatedElementValidator elementValidator = getElementValidator();
        if (elementValidator != null && !erroneousElements.contains(member)) {
            boolean shouldValidate = !(annotationName.equals(AliasFor.class.getName())) &&
                    (!(resolvedValue instanceof String) || !resolvedValue.toString().contains("${"));
            if (shouldValidate) {
                shouldValidate = isValidationRequired(member);
            }
            if (shouldValidate) {
                AnnotationMetadata metadata;
                try {
                    validating = false;
                    metadata = buildDeclared(member);
                } finally {
                    validating = true;
                }

                final Set<String> errors = elementValidator.validatedAnnotatedElement(new AnnotatedElement() {

                    @Override
                    public String getName() {
                        return memberName;
                    }

                    @Override
                    public AnnotationMetadata getAnnotationMetadata() {
                        return metadata;
                    }
                }, resolvedValue);

                if (CollectionUtils.isNotEmpty(errors)) {
                    erroneousElements.add(member);
                    for (String error : errors) {
                        error = "@" + NameUtils.getSimpleName(annotationName) + "." + memberName + ": " + error;
                        addError(originatingElement, error);
                    }
                }
            }
        }
    }

    /**
     * Return whether the given member requires validation.
     *
     * @param member The member
     * @return True if it is
     */
    protected abstract boolean isValidationRequired(T member);

    /**
     * Obtains the element validator.
     *
     * @return The validator.
     */
    @Nullable
    protected AnnotatedElementValidator getElementValidator() {
        return ELEMENT_VALIDATOR;
    }

    /**
     * Adds an error.
     *
     * @param originatingElement The originating element
     * @param error              The error
     */
    protected abstract void addError(T originatingElement, String error);

    /**
     * Adds a warning.
     *
     * @param originatingElement The originating element
     * @param warning            The warning
     */
    protected abstract void addWarning(T originatingElement, String warning);

    /**
     * Read the given member and value, applying conversions if necessary, and place the data in the given map.
     *
     * @param originatingElement The originating element
     * @param member             The member
     * @param annotationName     The annotation name
     * @param memberName         The member name
     * @param annotationValue    The value
     * @return The object
     */
    protected abstract Object readAnnotationValue(T originatingElement, T member, String annotationName, String memberName, Object annotationValue);

    /**
     * Read the raw default annotation values from the given annotation.
     *
     * @param annotationName annotation name
     * @param annotationType the type
     * @return The values
     */
    protected abstract Map<? extends T, ?> readAnnotationDefaultValues(String annotationName, T annotationType);

    /**
     * Read the raw default annotation values from the given annotation.
     *
     * <p>Implementations must report a default for every member that declares one, whatever the shape of the default
     * expression: a constant, an enum constant, a class literal, an array literal (including the empty array) or a
     * nested annotation.</p>
     *
     * <p>{@code includeEmptyValues} only concerns the empty <i>string</i>: when it is not set, a member whose default
     * is the empty string is reported as having no default, which keeps the written annotation metadata smaller. An
     * empty array default is always reported. See {@code JavaAnnotationMetadataBuilder#isValidDefaultValue} for the
     * rationale. All language implementations must apply this rule identically.</p>
     *
     * @param annotationName annotation name
     * @param annotationType the type
     * @param includeEmptyValues Whether empty values should be included
     * @return The values
     * @since 5.1.0
     */
    protected Map<? extends T, ?> readAnnotationDefaultValues(String annotationName, T annotationType, boolean includeEmptyValues) {
        return readAnnotationDefaultValues(annotationName, annotationType);
    }

    /**
     * Read the raw annotation values from the given annotation.
     *
     * @param annotationMirror The annotation
     * @return The values
     */
    protected abstract Map<? extends T, ?> readAnnotationRawValues(A annotationMirror);

    /**
     * Resolve the annotations values from the given member for the given type.
     *
     * @param originatingElement The originating element
     * @param member             The member
     * @param annotationType     The type
     * @param <K>                The annotation type
     * @return The values
     */
    protected abstract <K extends Annotation> Optional<AnnotationValue<K>> getAnnotationValues(T originatingElement, T member, Class<K> annotationType);

    /**
     * Read the name of an annotation member.
     *
     * @param member The member
     * @return The name
     */
    protected abstract String getAnnotationMemberName(T member);

    /**
     * Obtain the name of the repeatable annotation if the annotation is one.
     *
     * @param annotationMirror The annotation mirror
     * @return Return the name or null
     */
    @Nullable
    protected abstract String getRepeatableName(A annotationMirror);

    /**
     * Obtain the name of the repeatable annotation if the annotation is one.
     *
     * @param annotationType The annotation mirror
     * @return Return the name or null
     */
    @Nullable
    protected abstract String getRepeatableContainerNameForType(T annotationType);

    /**
     * @param annotationElement The annotation element
     * @param annotationType    The annotation type
     * @return The annotation value
     */
    protected AnnotationValue<?> readNestedAnnotationValue(T annotationElement, A annotationType) {
        return readNestedAnnotationValue(annotationElement, annotationType, new HashMap<>());
    }

    /**
     * @param annotationElement The annotation element
     * @param annotationType    The annotation type
     * @param resolvedDefaults resoldved defaults
     * @return The annotation value
     */
    protected AnnotationValue<?> readNestedAnnotationValue(T annotationElement, A annotationType, Map<String, Map<CharSequence, Object>> resolvedDefaults) {
        final String annotationTypeName = getAnnotationTypeName(annotationType);
        Map<? extends T, ?> annotationValues = readAnnotationRawValues(annotationType);
        T theType = getTypeForAnnotation(annotationType);
        // A nested annotation carries no native type, the retention of what it composes resolves it by name
        processedAnnotationTypes.putIfAbsent(annotationTypeName, theType);
        // a nested annotation records its non-binding members as an annotation of the element does, so that a
        // binding member holding it is compared without them
        Set<String> nonBindingMembers = getNonBindingMembers(annotationTypeName, theType, annotationValues);
        if (annotationValues.isEmpty()) {
            Map<CharSequence, Object> annotationDefaults = resolveAnnotationDefaults(theType, annotationTypeName, resolvedDefaults);
            Map<CharSequence, Object> values = nonBindingMembers.isEmpty()
                ? Collections.emptyMap()
                : Map.of(AnnotationUtil.NON_BINDING_ATTRIBUTE, nonBindingMembers.toArray(String[]::new));
            return new AnnotationValue<>(annotationTypeName, values, annotationDefaults);
        }

        Map<CharSequence, Object> resolvedValues = CollectionUtils.newLinkedHashMap(annotationValues.size());
        for (Map.Entry<? extends T, ?> entry : annotationValues.entrySet()) {
            T member = entry.getKey();
            Optional<AnnotationValue<AliasFor>> aliasForValues = getAnnotationValues(annotationElement, member, AliasFor.class);
            Object annotationValue = entry.getValue();
            if (aliasForValues.isPresent()) {
                AnnotationValue<AliasFor> aliasFor = aliasForValues.get();
                Optional<String> aliasMember = aliasFor.stringValue(ALIAS_FOR_MEMBER);
                Optional<String> aliasAnnotation = aliasFor.stringValue("annotation");
                Optional<String> aliasAnnotationName = aliasFor.stringValue("annotationName");
                if (aliasMember.isPresent() && !(aliasAnnotation.isPresent() || aliasAnnotationName.isPresent())) {
                    String aliasedNamed = aliasMember.get();
                    readAnnotationRawValues(annotationElement,
                            annotationTypeName,
                            member,
                            aliasedNamed,
                            annotationValue,
                            resolvedValues);
                }
            }
            String memberName = getAnnotationMemberName(member);
            readAnnotationRawValues(annotationElement,
                    annotationTypeName,
                    member,
                    memberName,
                    annotationValue,
                    resolvedValues);

        }
        if (!nonBindingMembers.isEmpty()) {
            resolvedValues.put(AnnotationUtil.NON_BINDING_ATTRIBUTE, nonBindingMembers.toArray(String[]::new));
        }
        Map<CharSequence, Object> annotationDefaults = resolveAnnotationDefaults(theType, annotationTypeName, resolvedDefaults);
        return new AnnotationValue<>(annotationTypeName, resolvedValues, annotationDefaults);
    }

    private Map<CharSequence, Object> resolveAnnotationDefaults(T annotationElement, String annotationTypeName, Map<String, Map<CharSequence, Object>> resolvedDefaults) {
        Map<CharSequence, Object> defaults = resolvedDefaults.get(annotationTypeName);
        if (defaults != null) {
            return defaults;
        }
        defaults = new LinkedHashMap<>();
        // To prevent recursion we set the map and modify it later
        resolvedDefaults.put(annotationTypeName, defaults);
        Map<? extends T, ?> nativeDefaultValues = readAnnotationDefaultValues(annotationTypeName, annotationElement);
        Map<CharSequence, Object> annotationDefaults = getAnnotationDefaults(annotationElement, annotationTypeName, nativeDefaultValues, resolvedDefaults);
        if (annotationDefaults != null) {
            defaults.putAll(annotationDefaults);
        }
        return defaults;
    }

    /**
     * Return a mirror for the given annotation.
     *
     * @param annotationName The annotation name
     * @return An optional mirror
     */
    protected abstract Optional<T> getAnnotationMirror(String annotationName);

    /**
     * Detect evaluated expression in annotation value.
     *
     * @param value - Annotation value
     * @return if value contains evaluated expression
     */
    protected boolean isEvaluatedExpression(@Nullable Object value) {
        if (value instanceof String str) {
            return str.indexOf("#{") >= 0 && EXPRESSION_COMPILED_PATTERN.matcher(str).matches();
        }
        if (value instanceof String[] strArray) {
            for (String s : strArray) {
                if (s != null && s.indexOf("#{") >= 0 && EXPRESSION_COMPILED_PATTERN.matcher(s).matches()) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Wraps original annotation value to make it processable at later stages.
     *
     * @param originatingElement originating annotated element
     * @param annotationName annotation name
     * @param memberName annotation member name
     * @param initialAnnotationValue original annotation value
     * @return expression reference
     */
    protected Object buildEvaluatedExpressionReference(T originatingElement,
                                                       String annotationName,
                                                       String memberName,
                                                       Object initialAnnotationValue) {
        String originatingClassName = getOriginatingClassName(originatingElement);
        if (originatingClassName != null) {
            String element = getExpressionElementName(originatingElement);
            if (element != null) {
                String exprClassName = EvaluatedExpressionClassNames.name(originatingClassName, element, annotationName, memberName, initialAnnotationValue);
                EvaluatedExpressionClassNames.originatingElementRead(exprClassName, isReadFromClassFile(originatingElement));
                return new EvaluatedExpressionReference(initialAnnotationValue, annotationName, memberName, exprClassName);
            }
            String packageName = NameUtils.getPackageName(originatingClassName);
            String simpleClassName = NameUtils.getSimpleName(originatingClassName);
            String exprClassName = "%s.$%s%s".formatted(packageName, simpleClassName, EvaluatedExpressionReferenceCounter.EXPR_SUFFIX);

            Integer expressionIndex = EvaluatedExpressionReferenceCounter.nextIndex(getCompilation(), exprClassName);

            return new EvaluatedExpressionReference(initialAnnotationValue, annotationName, memberName, exprClassName + expressionIndex);
        } else {
            return initialAnnotationValue;
        }

    }

    @Nullable
    protected abstract String getOriginatingClassName(T orginatingElement);

    /**
     * Describes the annotated element for the name of the class of an evaluated expression declared on it, see
     * {@link EvaluatedExpressionClassNames}: segments separated by {@code $}, the kind of the element first, with the
     * erased signature of a method or constructor in parentheses, for example {@code type}, {@code field$name},
     * {@code method$name(java.lang.String,int)} or {@code constructor(int)$param0}. A parameter is described by its
     * index, which a class file keeps, rather than by its name. The description is the same whether the element is
     * compiled from a source or read from a class file.
     *
     * @param originatingElement The annotated element
     * @return The description, or {@code null} to number the expression classes of the class instead
     * @since 5.3.0
     */
    @Internal
    @Nullable
    protected String getExpressionElementName(T originatingElement) {
        return null;
    }

    /**
     * Identifies the compilation by an object of the compiler that every builder of the compilation shares, for the
     * numbers of the expression classes.
     *
     * @return The compilation, or an object all compilations share when the language has none
     * @since 5.3.4
     */
    @Internal
    protected Object getCompilation() {
        return AbstractAnnotationMetadataBuilder.class;
    }

    /**
     * Whether the class declaring the annotated element is read from a class file rather than compiled from a source
     * of the compilation. The compilation of that class wrote the classes of the evaluated expressions of the element,
     * which are then not written again when they are found.
     *
     * @param originatingElement The annotated element
     * @return Whether it is read from a class file
     * @since 5.3.0
     */
    @Internal
    protected boolean isReadFromClassFile(T originatingElement) {
        return false;
    }

    /**
     * Get the annotation member.
     *
     * @param annotationElement The annotation element
     * @param member            The member
     * @return The annotation member element
     */
    @Nullable
    protected abstract T getAnnotationMember(T annotationElement, CharSequence member);

    /**
     * Obtain the annotation mappers for the given annotation name.
     *
     * @param annotationName The annotation name
     * @param <K>            The annotation type
     * @return The mappers
     */
    @Nullable
    protected <K extends Annotation> List<AnnotationMapper<K>> getAnnotationMappers(String annotationName) {
        return (List) ANNOTATION_MAPPERS.get(annotationName);
    }

    /**
     * Obtain the transformers mappers for the given annotation name.
     *
     * @param annotationName The annotation name
     * @param <K>            The annotation type
     * @return The transformers
     */
    @Nullable
    protected <K extends Annotation> List<AnnotationTransformer<K>> getAnnotationTransformers(String annotationName) {
        return (List) ANNOTATION_TRANSFORMERS.get(annotationName);
    }

    /**
     * Obtain the remappers for the given annotation package.
     *
     * @param packageName The annotation package
     * @return The remappers
     * @since 5.2.0
     */
    protected List<AnnotationRemapper> getAnnotationRemappers(String packageName) {
        List<AnnotationRemapper> annotationRemappers = ANNOTATION_REMAPPERS.get(packageName);
        if (annotationRemappers == null) {
            return ALL_ANNOTATION_REMAPPERS;
        }
        return CollectionUtils.concat(annotationRemappers, ALL_ANNOTATION_REMAPPERS);
    }

    /**
     * Returns the visitor context for this implementation.
     *
     * @return The visitor context
     */
    protected abstract VisitorContext getVisitorContext();

    @Nullable
    private Map<CharSequence, Object> getAnnotationDefaults(T originatingElement,
                                                            String annotationName,
                                                            @Nullable Map<? extends T, ?> elementDefaultValues,
                                                            Map<String, Map<CharSequence, Object>> resolvedDefaults) {
        if (elementDefaultValues == null) {
            return null;
        }
        Map<CharSequence, Object> defaultValues = CollectionUtils.newLinkedHashMap(elementDefaultValues.size());
        for (Map.Entry<? extends T, ?> entry : elementDefaultValues.entrySet()) {
            T member = entry.getKey();
            String memberName = getAnnotationMemberName(member);
            if (!defaultValues.containsKey(memberName)) {
                Object annotationValue = entry.getValue();
                readAnnotationRawValues(originatingElement,
                        annotationName,
                        member,
                        memberName,
                        annotationValue,
                        defaultValues,
                        resolvedDefaults);
            }
        }
        return defaultValues;
    }

    private void processAnnotationAlias(Map<CharSequence, Object> annotationValues,
                                        Object annotationValue,
                                        AnnotationValue<AliasFor> aliasForAnnotation,
                                        List<IntroducedAlias> introducedAnnotations) {
        Optional<String> aliasAnnotation = aliasForAnnotation.stringValue("annotation");
        Optional<String> aliasAnnotationName = aliasForAnnotation.stringValue("annotationName");
        Optional<String> aliasMember = aliasForAnnotation.stringValue(ALIAS_FOR_MEMBER);

        if (aliasAnnotation.isPresent() || aliasAnnotationName.isPresent()) {
            if (aliasMember.isPresent()) {
                String aliasedAnnotation;
                aliasedAnnotation = aliasAnnotation.orElseGet(aliasAnnotationName::get);
                String aliasedMemberName = aliasMember.get();
                if (annotationValue != null) {
                    int aliasIndex = aliasForAnnotation.intValue("index").orElse(-1);
                    ProcessedAnnotation newAnnotation = toProcessedAnnotation(
                            AnnotationValue.builder(aliasedAnnotation, getRetentionPolicy(aliasedAnnotation))
                                    .members(Collections.singletonMap(aliasedMemberName, annotationValue))
                                    .build()
                    );
                    introducedAnnotations.add(new IntroducedAlias(newAnnotation, aliasIndex));
                    ProcessedAnnotation newNewAnnotation = processAliases(newAnnotation, introducedAnnotations);
                    if (newNewAnnotation != newAnnotation) {
                        for (int i = 0; i < introducedAnnotations.size(); i++) {
                            if (introducedAnnotations.get(i).getAnnotation() == newAnnotation) {
                                introducedAnnotations.set(i, new IntroducedAlias(newNewAnnotation, aliasIndex));
                                break;
                            }
                        }
                    }
                }
            }
        } else if (aliasMember.isPresent()) {
            String aliasedNamed = aliasMember.get();
            if (annotationValue != null) {
                annotationValues.put(aliasedNamed, annotationValue);
            }
        }
    }

    /**
     * Gets the retention policy for the given annotation.
     *
     * @param annotation The annotation
     * @return The retention policy
     */
    protected abstract RetentionPolicy getRetentionPolicy(T annotation);

    /**
     * Gets the retention policy for the given annotation.
     *
     * @param annotation The annotation
     * @return The retention policy
     */
    public RetentionPolicy getRetentionPolicy(String annotation) {
        return getAnnotationMirror(annotation).map(this::getRetentionPolicy).orElse(RetentionPolicy.RUNTIME);
    }

    private AnnotationMetadata buildInternalMulti(
            List<T> parents,
            T element,
            MutableAnnotationMetadata annotationMetadata,
            boolean inheritTypeAnnotations,
            boolean declaredOnly) {
        List<T> hierarchy = buildHierarchy(element, inheritTypeAnnotations, declaredOnly);
        for (T parent : parents) {
            final List<T> parentHierarchy = buildHierarchy(parent, inheritTypeAnnotations, declaredOnly);
            if (hierarchy.isEmpty() && !parentHierarchy.isEmpty()) {
                hierarchy = parentHierarchy;
            } else {
                hierarchy.addAll(0, parentHierarchy);
            }
        }
        Collections.reverse(hierarchy);
        for (T currentElement : hierarchy) {
            if (currentElement == null) {
                continue;
            }
            List<? extends A> annotationHierarchy = getAnnotationsForType(currentElement);

            if (annotationHierarchy.isEmpty()) {
                continue;
            }

            boolean originatingElementIsSameParent = parents.contains(currentElement);
            boolean isDeclared = currentElement == element;
            addAnnotations(
                    annotationMetadata,
                    currentElement,
                    originatingElementIsSameParent,
                    isDeclared,
                    annotationHierarchy
            );

        }
        if (!annotationMetadata.hasDeclaredStereotype(AnnotationUtil.SCOPE) && annotationMetadata.hasDeclaredStereotype(
                DefaultScope.class)) {
            Optional<String> value = annotationMetadata.stringValue(DefaultScope.class);
            value.ifPresent(name -> annotationMetadata.addDeclaredAnnotation(name, Collections.emptyMap()));
        }
        postProcess(annotationMetadata, element);
        return annotationMetadata;
    }

    protected void postProcess(MutableAnnotationMetadata mutableAnnotationMetadata,
                               T element) {
        //no-op
    }

    private void addAnnotations(MutableAnnotationMetadata annotationMetadata,
                                T element,
                                boolean alwaysIncludeAnnotation,
                                boolean isDeclared,
                                List<? extends A> annotationHierarchy) {
        Stream<? extends A> stream = annotationHierarchy.stream();
        Stream<ProcessedAnnotation> annotationValues = annotationMirrorToAnnotationValue(stream, element);
        addAnnotations(annotationMetadata, annotationValues, isDeclared, alwaysIncludeAnnotation);
    }

    private Stream<ProcessedAnnotation> annotationMirrorToAnnotationValue(Stream<? extends A> stream,
                                                                          T element) {
        return stream
                .filter(annotationMirror -> {
                    String annotationName = getAnnotationTypeName(annotationMirror);
                    if (!annotationName.equals(AnnotationUtil.ANN_INHERITED)
                            && (AnnotationUtil.INTERNAL_ANNOTATION_NAMES.contains(annotationName) || isExcludedAnnotation(element, annotationName))) {
                        return false;
                    }
                    if (DEPRECATED_ANNOTATION_NAMES.containsKey(annotationName)) {
                        addWarning(element,
                                "Usages of deprecated annotation " + annotationName + " found. You should use " + DEPRECATED_ANNOTATION_NAMES.get(
                                        annotationName) + " instead.");
                    }
                    return true;
                }).map(annotationMirror -> createAnnotationValue(element, annotationMirror));
    }

    // The value of this method can be cached
    private ProcessedAnnotation createAnnotationValue(T originatingElement,
                                                      A annotationMirror) {
        String annotationName = getAnnotationTypeName(annotationMirror);
        final T annotationType = getTypeForAnnotation(annotationMirror);
        RetentionPolicy retentionPolicy = getRetentionPolicy(annotationType);

        Map<? extends T, ?> elementValues = readAnnotationRawValues(annotationMirror);
        Map<CharSequence, Object> annotationValues;
        if (CollectionUtils.isEmpty(elementValues)) {
            annotationValues = new LinkedHashMap<>(3);
        } else {
            annotationValues = new LinkedHashMap<>(5);
            for (Map.Entry<? extends T, ?> entry : elementValues.entrySet()) {
                T member = entry.getKey();

                if (member == null) {
                    continue;
                }

                Object annotationValue = entry.getValue();
                if (hasAnnotations(member) && buildMemberMetadata(annotationName, member).hasAnnotation(InstantiatedMember.class)) {
                    final String memberName = getAnnotationMemberName(member);
                    final Object rawValue = readAnnotationValue(originatingElement, member, annotationName, memberName, annotationValue);
                    if (rawValue instanceof AnnotationClassValue<?> annotationClassValue) {
                        annotationValues.put(memberName, new AnnotationClassValue<>(annotationClassValue.getName(), true));
                    }
                }

                readAnnotationRawValues(originatingElement,
                        annotationName,
                        member,
                        getAnnotationMemberName(member),
                        annotationValue,
                        annotationValues);

            }
        }

        Set<String> nonBindingMembers = getNonBindingMembers(annotationName, annotationType, elementValues);
        if (!nonBindingMembers.isEmpty()) {
            annotationValues.put(AnnotationUtil.NON_BINDING_ATTRIBUTE, nonBindingMembers.toArray(String[]::new));
        }

        Map<CharSequence, Object> defaultValues = getCachedAnnotationDefaults(annotationName, annotationType);

        return new ProcessedAnnotation(
                annotationType,
                new AnnotationValue<>(annotationName, annotationValues, defaultValues, retentionPolicy),
                true
        );
    }

    /**
     * The members of an annotation type that are annotated {@link NonBinding}, followed by
     * {@link AnnotationUtil#NON_BINDING_ATTRIBUTE} itself, which is what every occurrence of the annotation
     * records under that attribute. Every member is read, written or not, so that an occurrence leaving a
     * non-binding member at its default records it as non-binding too: a lookup that writes the member can
     * then see that it does not take part in the comparison.
     *
     * <p>The members of an annotation type are the ones the occurrence writes and the ones that have a default,
     * which between them are all of them, so the two are read rather than the type asked for its members. The
     * metadata of a member is the compilation's view of it, the one a {@link io.micronaut.inject.visitor.TypeElementVisitor}
     * reads and mutates through the annotation interface's elements (see
     * {@link #getAnnotationMemberMetadata(String, Object, Object)}), so that a member a visitor marks
     * {@link NonBinding} while the compilation runs is recorded on the occurrences read afterwards. That view is
     * cached per element for the compilation cycle, and the answer is not cached any further: it is derived from
     * it on every occurrence, as the view may change between two.</p>
     *
     * @param annotationName The annotation name
     * @param annotationType The annotation type
     * @param elementValues  The members the occurrence writes
     * @return The non-binding members, or an empty set when there are none
     */
    private Set<String> getNonBindingMembers(String annotationName, T annotationType, @Nullable Map<? extends T, ?> elementValues) {
        Map<? extends T, ?> defaultMembers = readAnnotationDefaultValues(annotationName, annotationType, true);
        boolean hasDefaults = !defaultMembers.isEmpty();
        boolean hasWritten = elementValues != null && !elementValues.isEmpty();
        if (!hasDefaults && !hasWritten) {
            return Collections.emptySet();
        }
        Set<String> nonBindingMembers = null;
        if (hasDefaults) {
            for (T member : defaultMembers.keySet()) {
                if (member != null && (hasAnnotations(member) || MUTATIONS.get().any)
                    && getAnnotationMemberMetadata(annotationName, annotationType, member).hasAnnotation(NonBinding.class)) {
                    if (nonBindingMembers == null) {
                        nonBindingMembers = new LinkedHashSet<>(2);
                    }
                    nonBindingMembers.add(getElementName(member));
                }
            }
        }
        if (elementValues != null && !elementValues.isEmpty()) {
            for (T member : elementValues.keySet()) {
                if (member != null && (!hasDefaults || !defaultMembers.containsKey(member))
                    && (hasAnnotations(member) || MUTATIONS.get().any)
                    && getAnnotationMemberMetadata(annotationName, annotationType, member).hasAnnotation(NonBinding.class)) {
                    if (nonBindingMembers == null) {
                        nonBindingMembers = new LinkedHashSet<>(2);
                    }
                    nonBindingMembers.add(getElementName(member));
                }
            }
        }
        if (nonBindingMembers == null) {
            return Collections.emptySet();
        }
        nonBindingMembers.add(AnnotationUtil.NON_BINDING_ATTRIBUTE);
        return Collections.unmodifiableSet(nonBindingMembers);
    }

    /**
     * The compilation's view of the metadata of a member of an annotation type: the metadata the member's
     * element answers, with the mutations a {@link io.micronaut.inject.visitor.TypeElementVisitor} made to it.
     * The metadata is looked up, and built when it is not cached yet, under the key the member's element uses
     * (see {@link #lookupOrBuildForMethod(Object, Object)}), so that a mutation made through the element is
     * seen here and a build made here is reused by the element.
     *
     * <p>Building the metadata reads the annotations on the member, and an occurrence of an annotation type
     * found there reads its own members in turn, which may lead back to this member: a member annotated with
     * its own annotation type, or two annotation types whose members are annotated with each other. The build of
     * a member that is already being built answers empty metadata rather than starting over (see
     * {@link #lookupOrBuild(Object, Object)}), so an occurrence nested in a member's metadata may not record the
     * non-binding members of its type; nothing resolves by one.</p>
     *
     * <p>An implementation whose annotation members are not keyed as methods overrides this to look the
     * metadata up under the key the member's element uses.</p>
     *
     * @param annotationName The annotation type the member belongs to
     * @param annotationType The annotation type
     * @param member         The member
     * @return The metadata
     * @since 5.3.0
     */
    protected AnnotationMetadata getAnnotationMemberMetadata(String annotationName, T annotationType, T member) {
        return lookupOrBuildForMethod(annotationType, member).getAnnotationMetadata();
    }

    /**
     * The metadata of a member of an annotation type, from the annotations declared on the member other than
     * the annotation type itself, read for an {@link InstantiatedMember}. The members of an annotation type that
     * is already being read, further up the stack, answer no metadata rather than being read again (see
     * {@link #READING_MEMBERS}).
     *
     * @param annotationName The annotation type the member belongs to
     * @param member         The member
     * @return The metadata
     */
    private MutableAnnotationMetadata buildMemberMetadata(String annotationName, T member) {
        final MutableAnnotationMetadata memberMetadata = new MutableAnnotationMetadata();
        final Set<String> readingMembers = READING_MEMBERS.get();
        if (!readingMembers.add(annotationName)) {
            return memberMetadata;
        }
        try {
            final List<? extends A> annotationsForMember = getAnnotationsForType(member)
                    .stream().filter((a) -> !getAnnotationTypeName(a).equals(annotationName))
                    .toList();
            addAnnotations(memberMetadata, member, false, true, annotationsForMember);
            return memberMetadata;
        } finally {
            readingMembers.remove(annotationName);
        }
    }

    /**
     * Get the cached annotation defaults.
     *
     * @param annotationName The annotation name
     * @param annotationType The annotation type
     * @return The defaults
     */
    protected Map<CharSequence, Object> getCachedAnnotationDefaults(String annotationName, T annotationType) {
        Map<CharSequence, Object> defaultValues;
        final Map<CharSequence, Object> defaults = ANNOTATION_DEFAULTS.get().get(annotationName);
        if (defaults != null) {
            defaultValues = new LinkedHashMap<>(defaults);
        } else {
            Map<? extends T, ?> annotationDefaultValues = readAnnotationDefaultValues(annotationName, annotationType);
            defaultValues = getAnnotationDefaults(annotationType, annotationName, annotationDefaultValues, new LinkedHashMap<>());
            if (defaultValues != null && !defaultValues.isEmpty()) {
                // Don't cache empty values is it can be invalid annotation type provided by KSP or Groovy
                // Add the default for any retention type annotation
                ANNOTATION_DEFAULTS.get().put(annotationName, new LinkedHashMap<>(defaultValues));
            } else {
                defaultValues = Collections.emptyMap();
            }
        }
        return defaultValues;
    }

    private void handleAnnotationAlias(T originatingElement,
                                       Map<CharSequence, Object> annotationValues,
                                       T annotationMember,
                                       Object annotationValue,
                                       List<IntroducedAlias> introducedAnnotations) {
        Optional<AnnotationValue<Aliases>> aliases = getAnnotationValues(originatingElement, annotationMember, Aliases.class);
        if (aliases.isPresent()) {
            for (AnnotationValue<AliasFor> av : aliases.get().<AliasFor>getAnnotations(AnnotationMetadata.VALUE_MEMBER)) {
                processAnnotationAlias(
                        annotationValues,
                        annotationValue,
                        av,
                        introducedAnnotations
                );
            }
        } else {
            Optional<AnnotationValue<AliasFor>> aliasForValues = getAnnotationValues(originatingElement, annotationMember, AliasFor.class);
            if (aliasForValues.isPresent()) {
                processAnnotationAlias(
                        annotationValues,
                        annotationValue,
                        aliasForValues.get(),
                        introducedAnnotations
                );
            } else {
                for (AnnotationValue<AliasFor> aliasFor : getTransformedAliasForValues(annotationMember)) {
                    processAnnotationAlias(
                            annotationValues,
                            annotationValue,
                            aliasFor,
                            introducedAnnotations
                    );
                }
            }
        }
    }

    /**
     * Allows member annotations without a compile-time dependency on Micronaut (e.g. an annotation like
     * {@code jakarta.validation.OverridesAttribute}) to act as an {@link AliasFor} by running the
     * registered {@link AnnotationTransformer}s over the annotations declared on the annotation member.
     * Any {@link AliasFor} or {@link Aliases} values produced by a transformer are treated as if they
     * were declared on the member directly. A produced {@link AliasFor} without a {@code member} value
     * defaults to the name of the annotated member.
     *
     * @param annotationMember The annotation member
     * @return The alias values produced by transformers, or an empty list
     */
    private List<AnnotationValue<AliasFor>> getTransformedAliasForValues(T annotationMember) {
        List<? extends A> memberAnnotations = getAnnotationsForType(annotationMember);
        if (memberAnnotations.isEmpty()) {
            return Collections.emptyList();
        }
        List<AnnotationValue<AliasFor>> aliases = null;
        for (A memberAnnotation : memberAnnotations) {
            String annotationName = getAnnotationTypeName(memberAnnotation);
            List<AnnotationTransformer<Annotation>> transformers = getAnnotationTransformers(annotationName);
            if (CollectionUtils.isEmpty(transformers)) {
                continue;
            }
            AnnotationValue<Annotation> memberAnnotationValue =
                    (AnnotationValue<Annotation>) createAnnotationValue(annotationMember, memberAnnotation).getAnnotationValue();
            for (AnnotationTransformer<Annotation> transformer : transformers) {
                boolean transformed = false;
                for (AnnotationValue<?> transformedValue : transformer.transform(memberAnnotationValue, getVisitorContext())) {
                    if (transformedValue == memberAnnotationValue) {
                        continue;
                    }
                    transformed = true;
                    if (aliases == null) {
                        aliases = new ArrayList<>(3);
                    }
                    collectAliasForValues(aliases, annotationMember, transformedValue);
                }
                if (transformed) {
                    // The annotation was replaced, don't apply the remaining transformers to the original value
                    break;
                }
            }
        }
        return aliases == null ? Collections.emptyList() : aliases;
    }

    private void collectAliasForValues(List<AnnotationValue<AliasFor>> aliases, T annotationMember, AnnotationValue<?> annotationValue) {
        if (annotationValue.getAnnotationName().equals(Aliases.class.getName())) {
            for (AnnotationValue<AliasFor> aliasFor : annotationValue.<AliasFor>getAnnotations(AnnotationMetadata.VALUE_MEMBER)) {
                collectAliasForValues(aliases, annotationMember, aliasFor);
            }
        } else if (annotationValue.getAnnotationName().equals(AliasFor.class.getName())) {
            AnnotationValue<AliasFor> aliasFor = (AnnotationValue<AliasFor>) annotationValue;
            if (aliasFor.stringValue(ALIAS_FOR_MEMBER).isEmpty()) {
                // Default to the name of the annotated member, which the transformer cannot know
                aliasFor = aliasFor.mutate().member(ALIAS_FOR_MEMBER, getAnnotationMemberName(annotationMember)).build();
            }
            aliases.add(aliasFor);
        }
    }

    private void addAnnotations(MutableAnnotationMetadata annotationMetadata,
                                Stream<ProcessedAnnotation> stream,
                                boolean isDeclared,
                                boolean alwaysIncludeAnnotation) {

        ProcessingContext processingContext = new ProcessingContext(getVisitorContext());

        List<AnnotationValue<?>> annotationValues = stream
                .flatMap(processedAnnotation -> processAnnotation(processingContext, processedAnnotation))
                .<AnnotationValue<?>>map(ProcessedAnnotation::getAnnotationValue)
                .toList();

        addAnnotations(annotationMetadata, isDeclared, false, alwaysIncludeAnnotation, List.of(
                Map.entry(
                        List.of(), annotationValues
                )
        ), processingContext.repeatableToContainer);
    }

    private void addAnnotations(MutableAnnotationMetadata annotationMetadata,
                                boolean isDeclared,
                                boolean isStereotype,
                                boolean alwaysIncludeAnnotation,
                                List<Map.Entry<List<String>, List<AnnotationValue<?>>>> annotations,
                                Map<String, String> repeatableToContainer) {

        // We need to add annotations by their levels:
        // 1. The annotation
        // 2. Stereotypes defined on the annotation
        // 3. The stereotypes of the stereotypes added in #2
        // 3. The stereotypes of the stereotypes added in #3 etc

        List<Map.Entry<List<String>, List<AnnotationValue<?>>>> stereotypes = new ArrayList<>(annotations.size());

        for (Map.Entry<List<String>, List<AnnotationValue<?>>> e : annotations) {
            List<String> parentAnnotations = e.getKey();
            for (AnnotationValue<?> annotationValue : e.getValue()) {
                if (annotationValue.getAnnotationName().equals(AnnotationUtil.ANN_INHERITED)) {
                    continue;
                }
                if (isDeclared || isStereotype || alwaysIncludeAnnotation || isInherited(annotationValue.getStereotypes())) {

                    addAnnotation(
                            annotationMetadata,
                            parentAnnotations,
                            isDeclared,
                            isStereotype,
                            annotationValue,
                            repeatableToContainer);

                    List<String> newParentAnnotations = CollectionUtils.concat(parentAnnotations, annotationValue.getAnnotationName());

                    if (annotationValue.getStereotypes() != null) {
                        stereotypes.add(Map.entry(
                                newParentAnnotations,
                                annotationValue.getStereotypes()
                        ));
                    }

                }
            }

        }

        if (!stereotypes.isEmpty()) {
            addAnnotations(annotationMetadata, isDeclared, true, alwaysIncludeAnnotation, stereotypes, repeatableToContainer);
        }
    }

    private boolean isInherited(@Nullable List<AnnotationValue<?>> stereotypes) {
        if (stereotypes == null) {
            return false;
        }
        return stereotypes.stream().anyMatch(av -> av.getAnnotationName().equals(AnnotationUtil.ANN_INHERITED));
    }

    private Stream<ProcessedAnnotation> processAnnotation(ProcessingContext context,
                                                          ProcessedAnnotation processedAnnotation) {

        AnnotationValue<?> annotationValue = processedAnnotation.getAnnotationValue();
        if (AnnotationUtil.INTERNAL_ANNOTATION_NAMES.contains(annotationValue.getAnnotationName()) || context.isProcessed(annotationValue)) {
            return Stream.empty();
        }
        if (isImplicitRepeatableContainer(annotationValue)) {
            String repeatedName = annotationValue.getAnnotations(AnnotationMetadata.VALUE_MEMBER).getFirst().getAnnotationName();
            context.repeatableToContainer.put(repeatedName, annotationValue.getAnnotationName());
            return Stream.concat(
                processAnnotation(context, processedAnnotation.withAnnotationValue(containerWithoutOccurrences(annotationValue))),
                containedOccurrences(annotationValue)
                    .flatMap(occurrence -> processAnnotation(context, toProcessedAnnotation(occurrence)))
            );
        }
        if (processedAnnotation.getAnnotationType() != null) {
            String repeatableContainer = getRepeatableContainerNameForType(processedAnnotation.getAnnotationType());
            if (repeatableContainer != null) {
                // Collect the repeatable container from the annotation mirror for later
                context.repeatableToContainer.put(annotationValue.getAnnotationName(), repeatableContainer);
            }
        }

        // Add annotation default values
        processedAnnotation = addDefaults(processedAnnotation);
        // Check if the annotation has the stereotypes set manually, before adding alias stereotypes
        boolean stereotypesProvided = annotationValue.getStereotypes() != null;
        // First we need to process aliases; those either override declared stereotype members
        // or contribute stereotypes with higher priority
        List<IntroducedAlias> introducedAliases = new ArrayList<>(3);
        processedAnnotation = processAliases(processedAnnotation, introducedAliases);

        // The next invocation will invoke current method recursively till the stereotypes are processed.
        // That will build an annotation value tree with annotations and it's stereotypes.
        processedAnnotation = addStereotypes(context, processedAnnotation, stereotypesProvided, introducedAliases);
        // Next step is transforming, starting from the stereotypes moving up in the hierarchy.
        return transform(context, processedAnnotation)
                .flatMap(annotation -> flattenRepeatable(context, annotation))
                .map(this::addDefaults);
    }

    private ProcessedAnnotation addStereotypes(ProcessingContext context,
                                               ProcessedAnnotation processedAnnotation,
                                               boolean stereotypesProvided,
                                               List<IntroducedAlias> introducedAliases) {
        List<ProcessedAnnotation> stereotypes = Collections.emptyList();
        if (processedAnnotation.getAnnotationValue().getStereotypes() != null) {
            stereotypes = processedAnnotation.getAnnotationValue().getStereotypes().stream()
                .flatMap(stereotype -> isImplicitRepeatableContainer(stereotype)
                    // an implicit container gets the aliases, remappers and stereotypes of its occurrences, as a declared one does
                    ? processAnnotation(context, toProcessedAnnotation(stereotype))
                    : flattenRepeatable(context, toProcessedAnnotation(stereotype)).map(this::addDefaults))
                .toList();
        }
        if (!stereotypesProvided) {
            // The annotation doesn't have the stereotypes set manually
            // In this case `stereotypes` are aliases
            List<ProcessedAnnotation> extractedStereotypes = extractStereotypes(context, processedAnnotation);
            stereotypes = Stream.concat(
                // Some implementation like KSP and Groovy cannot extract proper compiler annotation type from an annotation name (@AliasFor(annotationName))
                // That prevents us to properly extract the annotation defaults
                // To fix it for the aliases we will try to set the annotation type and the defaults from the stereotype of the same annotation if present
                stereotypes.stream().map(annotation -> {
                    for (ProcessedAnnotation extractedStereotype : extractedStereotypes) {
                        if (extractedStereotype.getAnnotationValue().getAnnotationName().equals(annotation.getAnnotationValue().getAnnotationName())) {
                            return annotation
                                .withAnnotationType(extractedStereotype.annotationType)
                                .mutateAnnotationValue(builder -> builder.defaultValues(extractedStereotype.annotationValue.getDefaultValues()));
                        }
                    }
                    return annotation;
                }),
                extractedStereotypes.stream()
            ).toList();
        }
        if (!introducedAliases.isEmpty()) {
            stereotypes = applyIntroducedAliases(context, stereotypes, introducedAliases);
        }
        List<ProcessedAnnotation> addedStereotypes = getAddedStereotypes(context, processedAnnotation.annotationType);
        if (!addedStereotypes.isEmpty()) {
            stereotypes = CollectionUtils.concat(stereotypes, addedStereotypes);
        }
        List<ProcessedAnnotation> finalStereotypes = stereotypes;
        return processedAnnotation.mutateAnnotationValue(builder ->
            builder.replaceStereotypes(finalStereotypes.stream().<AnnotationValue<?>>map(ProcessedAnnotation::getAnnotationValue).toList())
        );
    }

    /**
     * Reconciles annotations introduced by aliases with the declared stereotypes. An alias whose
     * target annotation is declared as a stereotype overrides the declared member values — for a
     * repeatable target the occurrence selected by {@link AliasFor#index()} (all occurrences by
     * default). Aliases whose target is not declared contribute new stereotypes with higher
     * priority, as before.
     *
     * @param context The processing context
     * @param stereotypes The declared stereotypes
     * @param introducedAliases The annotations introduced by aliases
     * @return The reconciled stereotypes
     */
    private List<ProcessedAnnotation> applyIntroducedAliases(ProcessingContext context,
                                                             List<ProcessedAnnotation> stereotypes,
                                                             List<IntroducedAlias> introducedAliases) {
        List<ProcessedAnnotation> result = new ArrayList<>(stereotypes);
        List<ProcessedAnnotation> unmatched = new ArrayList<>(introducedAliases.size());
        for (IntroducedAlias alias : introducedAliases) {
            AnnotationValue<?> aliasValue = alias.getAnnotation().getAnnotationValue();
            String targetName = aliasValue.getAnnotationName();
            List<Integer> occurrences = new ArrayList<>(2);
            for (int i = 0; i < result.size(); i++) {
                if (result.get(i).getAnnotationValue().getAnnotationName().equals(targetName)) {
                    occurrences.add(i);
                }
            }
            if (occurrences.isEmpty()) {
                unmatched.add(alias.getAnnotation());
            } else if (alias.getIndex() < 0) {
                for (int position : occurrences) {
                    result.set(position, overrideMembers(context, result.get(position), aliasValue.getValues()));
                }
            } else if (alias.getIndex() < occurrences.size()) {
                int position = occurrences.get(alias.getIndex());
                result.set(position, overrideMembers(context, result.get(position), aliasValue.getValues()));
            }
            // An index outside the declared occurrences has no target and the alias is dropped
        }
        if (!unmatched.isEmpty()) {
            result.addAll(0, unmatched.stream().flatMap(a -> processAnnotation(context, a)).toList());
        }
        return result;
    }

    /**
     * Overrides the members of a declared stereotype occurrence with the values an alias introduces, and cascades
     * the override: an overridden member may itself alias a member of an annotation the occurrence composes, and
     * the occurrence's subtree was computed from the values it had before the override. The occurrence's aliases
     * are applied again with the overridden values, down to the leaves.
     *
     * @param context    The processing context
     * @param occurrence The declared stereotype occurrence, with its subtree computed
     * @param members    The member values the alias introduces
     * @return The overridden occurrence
     */
    private ProcessedAnnotation overrideMembers(ProcessingContext context,
                                                ProcessedAnnotation occurrence,
                                                Map<CharSequence, Object> members) {
        ProcessedAnnotation overridden = occurrence.mutateAnnotationValue(builder -> builder.members(members));
        List<AnnotationValue<?>> stereotypes = overridden.getAnnotationValue().getStereotypes();
        if (stereotypes == null || stereotypes.isEmpty()) {
            return overridden;
        }
        List<IntroducedAlias> cascaded = new ArrayList<>(2);
        overridden = processAliases(overridden, cascaded);
        if (cascaded.isEmpty()) {
            return overridden;
        }
        List<AnnotationValue<?>> overriddenStereotypes = applyIntroducedAliases(
            context,
            stereotypes.stream().map(this::toProcessedAnnotation).toList(),
            cascaded
        ).stream().<AnnotationValue<?>>map(ProcessedAnnotation::getAnnotationValue).toList();
        return overridden.mutateAnnotationValue(builder -> builder.replaceStereotypes(overriddenStereotypes));
    }

    private ProcessedAnnotation addDefaults(ProcessedAnnotation processedAnnotation) {
        processedAnnotation = addNonBindingMembers(processedAnnotation);
        processedAnnotation = addNestedDefaults(processedAnnotation);
        if (processedAnnotation.getAnnotationValue().getDefaultValues() != null) {
            return processedAnnotation;
        }
        if (processedAnnotation.annotationType != null) {
            Map<CharSequence, Object> annotationDefaults = getCachedAnnotationDefaults(
                    processedAnnotation.getAnnotationValue().getAnnotationName(),
                    processedAnnotation.annotationType
            );
            processedAnnotation = processedAnnotation.mutateAnnotationValue(builder -> builder.defaultValues(annotationDefaults));
        } else {
            processedAnnotation = processedAnnotation.mutateAnnotationValue(builder -> builder.defaultValues(Collections.emptyMap()));
        }
        return processedAnnotation;
    }

    /**
     * The annotation with the annotations its members hold, directly or in an array, completed as the annotation
     * itself is: with the defaults of their types and their non-binding members. Only a nested annotation that
     * carries no defaults is completed, one a visitor built with {@link AnnotationValue#builder(String)} and added
     * inside another annotation: a nested annotation read from the sources carries them already (see
     * {@link #readNestedAnnotationValue(Object, Object, Map)}). One whose type is not on the classpath is left as
     * it is.
     */
    private ProcessedAnnotation addNestedDefaults(ProcessedAnnotation processedAnnotation) {
        Map<CharSequence, Object> completedMembers = null;
        for (Map.Entry<CharSequence, Object> entry : processedAnnotation.getAnnotationValue().getValues().entrySet()) {
            Object value = entry.getValue();
            Object completed = value;
            if (value instanceof AnnotationValue<?> nested) {
                completed = addNestedAnnotationDefaults(nested);
            } else if (value instanceof AnnotationValue<?>[] nestedValues) {
                AnnotationValue<?>[] completedValues = null;
                for (int i = 0; i < nestedValues.length; i++) {
                    AnnotationValue<?> completedValue = addNestedAnnotationDefaults(nestedValues[i]);
                    if (completedValue != nestedValues[i]) {
                        if (completedValues == null) {
                            completedValues = nestedValues.clone();
                        }
                        completedValues[i] = completedValue;
                    }
                }
                if (completedValues != null) {
                    completed = completedValues;
                }
            }
            if (completed != value) {
                if (completedMembers == null) {
                    completedMembers = new LinkedHashMap<>(4);
                }
                completedMembers.put(entry.getKey(), completed);
            }
        }
        if (completedMembers == null) {
            return processedAnnotation;
        }
        Map<CharSequence, Object> members = completedMembers;
        return processedAnnotation.mutateAnnotationValue(builder -> builder.members(members));
    }

    private AnnotationValue<?> addNestedAnnotationDefaults(AnnotationValue<?> nested) {
        if (nested.getDefaultValues() != null) {
            return nested;
        }
        ProcessedAnnotation processed = toProcessedAnnotation(nested);
        if (processed.annotationType == null) {
            return nested;
        }
        return addDefaults(processed).getAnnotationValue();
    }

    /**
     * The annotation with its non-binding members recorded, for an occurrence that was not read from a mirror:
     * one a visitor added, one a mapper or transformer produced, or one a retained tree was read back with. An
     * occurrence that already records them, or whose type is not on the classpath, is left as it is.
     */
    private ProcessedAnnotation addNonBindingMembers(ProcessedAnnotation processedAnnotation) {
        if (processedAnnotation.nonBindingResolved) {
            return processedAnnotation;
        }
        AnnotationValue<?> annotationValue = processedAnnotation.getAnnotationValue();
        T annotationType = processedAnnotation.annotationType;
        if (annotationType == null || annotationValue.contains(AnnotationUtil.NON_BINDING_ATTRIBUTE)) {
            return processedAnnotation.withNonBindingResolved();
        }
        String annotationName = annotationValue.getAnnotationName();
        Map<CharSequence, Object> values = annotationValue.getValues();
        Map<T, Object> writtenMembers = null;
        if (!values.isEmpty()) {
            writtenMembers = new LinkedHashMap<>(values.size());
            for (CharSequence memberName : values.keySet()) {
                T member = getAnnotationMember(annotationType, memberName);
                if (member != null) {
                    writtenMembers.put(member, memberName);
                }
            }
        }
        Set<String> nonBindingMembers = getNonBindingMembers(annotationName, annotationType, writtenMembers);
        if (nonBindingMembers.isEmpty()) {
            return processedAnnotation.withNonBindingResolved();
        }
        String[] recorded = nonBindingMembers.toArray(String[]::new);
        return processedAnnotation.withNonBindingResolved().mutateAnnotationValue(builder -> builder.member(AnnotationUtil.NON_BINDING_ATTRIBUTE, recorded));
    }

    private List<ProcessedAnnotation> extractStereotypes(ProcessingContext context,
                                                         ProcessedAnnotation processedAnnotation) {
        AnnotationValue<?> annotationValue = processedAnnotation.getAnnotationValue();
        ProcessingContext newContext = context.withParent(processedAnnotation.annotationValue);

        if (processedAnnotation.annotationType == null) {
            // The annotation is not on the classpath
            // We set an empty collection to mark that stereotypes are processed
            return Collections.emptyList();
        }

        List<? extends A> nativeStereotypes = getAnnotationsForType(processedAnnotation.annotationType);
        if (nativeStereotypes.isEmpty()) {
            // We set an empty collection to mark that stereotypes are processed
            return Collections.emptyList();
        }
        String annotationName = annotationValue.getAnnotationName();
        String packageName = NameUtils.getPackageName(annotationName);
        boolean excludesStereotypes = AnnotationUtil.STEREOTYPE_EXCLUDES.contains(packageName) || annotationName.endsWith(".Nullable");
        return annotationMirrorToAnnotationValue(nativeStereotypes.stream(), processedAnnotation.annotationType)
                .filter(stereotypeAnnotation -> {
                    AnnotationValue<?> stereotypeAnnotationValue = stereotypeAnnotation.getAnnotationValue();
                    String stereotypeName = stereotypeAnnotationValue.getAnnotationName();
                    if (stereotypeName.equals(AnnotationUtil.ANN_INHERITED)) {
                        return true;
                    }
                    if (excludesStereotypes) {
                        return false;
                    }
                    // special case: don't add stereotype for @Nonnull when it's marked as UNKNOWN/MAYBE/NEVER.
                    // https://github.com/micronaut-projects/micronaut-core/issues/6795
                    if (stereotypeName.equals("jakarta.annotation.Nonnull")) {
                        String when = Objects.toString(stereotypeAnnotationValue.getValues().get("when"));
                        return !(when.equals("UNKNOWN") || when.equals("MAYBE") || when.equals("NEVER"));
                    }
                    return true;
                }).flatMap(stereotype -> processAnnotation(newContext, stereotype)).toList();
    }

    private Stream<ProcessedAnnotation> transform(ProcessingContext context,
                                                  ProcessedAnnotation toTransform) {
        // Transform annotation using:
        // - io.micronaut.inject.annotation.AnnotationMapper
        // - io.micronaut.inject.annotation.AnnotationRemapper
        // - io.micronaut.inject.annotation.AnnotationTransformer
        // Each result of the transformation will be also transformed
        return processAnnotationMappers(context, toTransform)
                .flatMap(annotation -> processAnnotationRemappers(context, annotation))
                .flatMap(annotation -> processAnnotationTransformers(context, annotation));
    }

    private Stream<ProcessedAnnotation> flattenRepeatable(ProcessingContext context, ProcessedAnnotation processedAnnotation) {
        // In a case of a repeatable container process it as a stream of repeatable annotation values
        AnnotationValue<?> annotationValue = processedAnnotation.getAnnotationValue();
        if (isRepeatableAnnotationContainer(annotationValue)) {
            String repeatedName = annotationValue.getAnnotations(AnnotationMetadata.VALUE_MEMBER).getFirst().getAnnotationName();
            String nativeContainer = findRepeatableContainerNameForType(repeatedName);
            context.repeatableToContainer.put(repeatedName, nativeContainer == null ? annotationValue.getAnnotationName() : nativeContainer);
            // Repeatable annotations container is being added with values
            // We will add every repeatable annotation separately to properly detect its container and run transformations
            return Stream.concat(
                    // Add repeatable container for possible stereotype annotation retrieval
                    // and additional members defined in the container annotation
                    Stream.of(toProcessedAnnotation(containerWithoutOccurrences(annotationValue))),
                    containedOccurrences(annotationValue).map(this::toProcessedAnnotation)
            );
        }
        return Stream.of(processedAnnotation);
    }

    /**
     * A repeatable container without the occurrences of its value: its other members, its defaults and the
     * stereotypes it was supplied with, retained when it retained them.
     *
     * @param container The container
     * @return The container without its occurrences
     */
    private AnnotationValue<?> containerWithoutOccurrences(AnnotationValue<?> container) {
        String name = container.getAnnotationName();
        Map<CharSequence, Object> containerValues = new LinkedHashMap<>(container.getValues());
        containerValues.remove(AnnotationMetadata.VALUE_MEMBER);
        List<AnnotationValue<?>> stereotypes = container.getStereotypes();
        if (stereotypes != null) {
            // supplied stereotypes are stored as they are, so they get the defaults of their types here
            stereotypes = stereotypes.stream()
                .<AnnotationValue<?>>map(stereotype -> addDefaults(toProcessedAnnotation(stereotype)).getAnnotationValue())
                .toList();
        }
        if (stereotypes != null && container.contains(AnnotationUtil.STEREOTYPES_MEMBER)) {
            containerValues.put(AnnotationUtil.STEREOTYPES_MEMBER, stereotypes.toArray(new AnnotationValue<?>[0]));
        }
        return new AnnotationValue<>(name, containerValues, container.getDefaultValues(), getRetentionPolicy(name), stereotypes);
    }

    /**
     * The occurrences a repeatable container holds, each with the retention of its type: read nested, they carry
     * the default retention, so a source-only annotation would otherwise reach the runtime metadata.
     *
     * @param container The container
     * @return The occurrences
     */
    private Stream<AnnotationValue<?>> containedOccurrences(AnnotationValue<?> container) {
        return container.getAnnotations(AnnotationMetadata.VALUE_MEMBER).stream()
            .map(occurrence -> AnnotationValue.builder(occurrence, getRetentionPolicy(occurrence.getAnnotationName())).build());
    }

    /**
     * @param annotationValue The annotation value
     * @return true if the annotation is a repeatable container
     */
    protected boolean isRepeatableAnnotationContainer(AnnotationValue<?> annotationValue) {
        List<AnnotationValue<Annotation>> repeatableAnnotations = annotationValue.getAnnotations(AnnotationMetadata.VALUE_MEMBER);
        if (repeatableAnnotations.isEmpty()) {
            return false;
        }
        String repeatableAnnotationName = repeatableAnnotations.getFirst().getAnnotationName();
        for (AnnotationValue<Annotation> repeatableAnnotation : repeatableAnnotations) {
            if (!repeatableAnnotationName.equals(repeatableAnnotation.getAnnotationName())) {
                // Unexpected state: different repeatable name
                return false;
            }
        }
        String container = findRepeatableContainerNameForType(repeatableAnnotationName);
        return container != null || isImplicitRepeatableContainer(annotationValue);
    }

    private boolean isImplicitRepeatableContainer(AnnotationValue<?> annotationValue) {
        List<AnnotationValue<Annotation>> occurrences = annotationValue.getAnnotations(AnnotationMetadata.VALUE_MEMBER);
        if (occurrences.isEmpty()) {
            return false;
        }
        String repeatedName = occurrences.getFirst().getAnnotationName();
        for (AnnotationValue<?> occurrence : occurrences) {
            if (!repeatedName.equals(occurrence.getAnnotationName())) {
                return false;
            }
        }
        // A container declared by @Repeatable takes precedence over remapper declarations.
        if (findRepeatableContainerNameForType(repeatedName) != null) {
            return false;
        }
        for (AnnotationRemapper remapper : getAnnotationRemappers(NameUtils.getPackageName(annotationValue.getAnnotationName()))) {
            if (remapper instanceof RepeatableAnnotationRemapper repeatableRemapper
                && repeatableRemapper.isRepeatableAnnotationContainer(annotationValue, getVisitorContext())) {
                return true;
            }
        }
        return false;
    }

    private ProcessedAnnotation processAliases(ProcessedAnnotation processedAnnotation,
                                               List<IntroducedAlias> introducedAnnotations) {
        T annotationType = processedAnnotation.getAnnotationType();
        if (annotationType == null) {
            return processedAnnotation;
        }
        AnnotationValue<?> annotationValue = processedAnnotation.getAnnotationValue();
        Map<CharSequence, Object> originalValues = annotationValue.getValues();
        Map<CharSequence, Object> defaultValues = annotationValue.getDefaultValues();
        if (originalValues.isEmpty() && (defaultValues == null || defaultValues.isEmpty())) {
            return processedAnnotation;
        }
        Map<CharSequence, Object> newValues = null;
        if (!originalValues.isEmpty()) {
            for (Map.Entry<CharSequence, Object> entry : originalValues.entrySet()) {
                CharSequence key = entry.getKey();
                Object value = entry.getValue();
                T member = getAnnotationMember(annotationType, key);
                if (member != null && hasAnnotations(member)) {
                    if (newValues == null) {
                        newValues = new LinkedHashMap<>(originalValues);
                    }
                    handleAnnotationAlias(
                            annotationType,
                            newValues,
                            member,
                            value,
                            introducedAnnotations
                    );
                }
            }
        }

        // Aliases marked with `applyDefault` also apply when the member is not explicitly set,
        // using the member's default value (e.g. jakarta.validation.OverridesAttribute semantics)
        if (defaultValues != null && !defaultValues.isEmpty()) {
            for (Map.Entry<CharSequence, Object> entry : defaultValues.entrySet()) {
                CharSequence key = entry.getKey();
                Object defaultValue = entry.getValue();
                if (defaultValue == null || (newValues != null ? newValues.containsKey(key) : originalValues.containsKey(key))) {
                    continue;
                }
                T member = getAnnotationMember(annotationType, key);
                if (member != null && hasAnnotations(member)) {
                    for (AnnotationValue<AliasFor> aliasFor : getMemberAliases(annotationType, member)) {
                        if (aliasFor.booleanValue("applyDefault").orElse(false)) {
                            if (newValues == null) {
                                newValues = new LinkedHashMap<>(originalValues);
                            }
                            processAnnotationAlias(newValues, defaultValue, aliasFor, introducedAnnotations);
                        }
                    }
                }
            }
        }

        // @AliasFor can modify the annotation values by aliasing to a member from the same annotation
        if (newValues == null || newValues.equals(originalValues)) {
            return processedAnnotation;
        }
        Map<CharSequence, Object> updatedValues = newValues;
        return processedAnnotation.mutateAnnotationValue(builder -> builder.members(updatedValues));
    }

    private List<AnnotationValue<AliasFor>> getMemberAliases(T originatingElement, T annotationMember) {
        Optional<AnnotationValue<Aliases>> aliases = getAnnotationValues(originatingElement, annotationMember, Aliases.class);
        if (aliases.isPresent()) {
            return aliases.get().getAnnotations(AnnotationMetadata.VALUE_MEMBER);
        }
        Optional<AnnotationValue<AliasFor>> aliasFor = getAnnotationValues(originatingElement, annotationMember, AliasFor.class);
        if (aliasFor.isPresent()) {
            return List.of(aliasFor.get());
        }
        return getTransformedAliasForValues(annotationMember);
    }

    private void addAnnotation(MutableAnnotationMetadata mutableAnnotationMetadata,
                               List<String> parentAnnotations,
                               boolean isDeclared,
                               boolean isStereotype,
                               AnnotationValue<?> annotationValue,
                               Map<String, String> repeatableToContainer) {

        String annotationName = annotationValue.getAnnotationName();
        Map<CharSequence, Object> annotationDefaults = annotationValue.getDefaultValues();
        if (annotationDefaults != null) {
            mutableAnnotationMetadata.addDefaultAnnotationValues(annotationName, annotationDefaults, annotationValue.getRetentionPolicy());
        } else {
            throw new IllegalStateException("Annotation should contain default values and an empty list " + annotationValue.getAnnotationName());
        }

        String repeatableContainer = repeatableToContainer.get(annotationName);
        if (repeatableContainer == null) {
            repeatableContainer = AnnotationMetadataSupport.getCoreRepeatableAnnotationsContainers().get(annotationName);
        }
        if (repeatableContainer == null) {
            repeatableContainer = findRepeatableContainerNameForType(annotationName);
        }
        Map<CharSequence, Object> annotationValues = annotationValue.getValues();
        Map<CharSequence, Object> retaining = withRetainedStereotypes(annotationValue);
        if (retaining != null) {
            // The retainable part of the computed tree is kept in a reserved member, so that it is stored, copied,
            // merged and written like any other member value. AnnotationValue#getValues() hides the member, so
            // the raw map is passed on from here.
            annotationValues = retaining;
            annotationValue = new AnnotationValue<>(annotationName, annotationValues, annotationDefaults, annotationValue.getRetentionPolicy(), null);
        }
        if (isStereotype) {
            if (repeatableContainer != null) {
                if (isDeclared) {
                    mutableAnnotationMetadata.addDeclaredRepeatableStereotype(
                            parentAnnotations,
                            repeatableContainer,
                            annotationValue
                    );
                } else {
                    mutableAnnotationMetadata.addRepeatableStereotype(
                            parentAnnotations,
                            repeatableContainer,
                            annotationValue
                    );
                }
            } else {
                if (isDeclared) {
                    mutableAnnotationMetadata.addDeclaredStereotype(
                            parentAnnotations,
                            annotationValue.getAnnotationName(),
                            annotationValues,
                            annotationValue.getRetentionPolicy()
                    );
                } else {
                    mutableAnnotationMetadata.addStereotype(
                            parentAnnotations,
                            annotationValue.getAnnotationName(),
                            annotationValues,
                            annotationValue.getRetentionPolicy()
                        );
                }
            }
        } else {
            if (repeatableContainer != null) {
                if (isDeclared) {
                    mutableAnnotationMetadata.addDeclaredRepeatable(repeatableContainer, annotationValue);
                } else {
                    mutableAnnotationMetadata.addRepeatable(repeatableContainer, annotationValue);
                }
            } else {
                if (isDeclared) {
                    mutableAnnotationMetadata.addDeclaredAnnotation(
                            annotationValue.getAnnotationName(),
                            annotationValues,
                            annotationValue.getRetentionPolicy()
                    );
                } else {
                    mutableAnnotationMetadata.addAnnotation(
                            annotationValue.getAnnotationName(),
                            annotationValues,
                            annotationValue.getRetentionPolicy()
                    );
                }
            }
        }
    }

    /**
     * Whether the given annotation is {@link Retainable}, which is the case when the marker is present anywhere
     * in its stereotype closure. An occurrence whose stereotypes were not computed, such as one flattened out of
     * a container, is answered from the metadata of its annotation type. An occurrence carrying a retained tree,
     * such as one read from the metadata of an annotation type, composes retainable annotations, although the
     * marker itself is not in the tree.
     *
     * @param annotationValue The annotation value
     * @return Whether the annotations composing it retain it
     */
    private boolean isRetainable(AnnotationValue<?> annotationValue) {
        if (!retainedTree(annotationValue).isEmpty()) {
            return true;
        }
        List<AnnotationValue<?>> stereotypes = annotationValue.getStereotypes();
        if (stereotypes == null) {
            String annotationName = annotationValue.getAnnotationName();
            T annotationType = getAnnotationMirror(annotationName)
                .orElseGet(() -> processedAnnotationTypes.get(annotationName));
            return annotationType != null && lookupOrBuildForType(annotationType).hasStereotype(RETAINABLE);
        }
        for (AnnotationValue<?> stereotype : stereotypes) {
            if (RETAINABLE.equals(stereotype.getAnnotationName()) || isRetainable(stereotype)) {
                return true;
            }
        }
        return false;
    }

    /**
     * The retained tree an annotation value carries in the reserved {@link AnnotationUtil#STEREOTYPES_MEMBER} member.
     *
     * @param annotationValue The annotation value
     * @return The retained annotations, empty when the value carries none
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private static List<AnnotationValue<?>> retainedTree(AnnotationValue<?> annotationValue) {
        if (!annotationValue.contains(AnnotationUtil.STEREOTYPES_MEMBER)) {
            return List.of();
        }
        return (List) annotationValue.getAnnotations(AnnotationUtil.STEREOTYPES_MEMBER);
    }

    /**
     * The values of an annotation as they are stored: the {@link Retainable} annotations composing it moved into
     * the reserved {@link AnnotationUtil#STEREOTYPES_MEMBER} member, where they are read back with
     * {@link AnnotationValue#getStereotypes()}, and every annotation nested in its members, alone or in an array,
     * retained by the same rules. Each retained occurrence keeps its own retainable stereotypes in turn; the
     * marker itself and annotations that are not retainable are left out.
     *
     * @param annotationValue The annotation value
     * @return The values carrying the retained stereotypes, or {@code null} when nothing is retained
     */
    @Nullable
    private Map<CharSequence, Object> withRetainedStereotypes(AnnotationValue<?> annotationValue) {
        return withRetainedStereotypes(annotationValue, new HashSet<>());
    }

    /**
     * The values of an annotation with the retained stereotypes, see {@link #withRetainedStereotypes(AnnotationValue)}.
     * An occurrence whose stereotypes were not computed, the contents of a repeatable container and annotations
     * nested in members, has them computed from its annotation type, with its own member values applied through
     * aliases, as for an occurrence declared on an element.
     *
     * @param annotationValue The annotation value
     * @param enclosing       The names of the annotations the value is retained in, which an annotation nested in
     *                        an occurrence of its own type does not retain again
     * @return The values carrying the retained stereotypes, or {@code null} when nothing is retained
     */
    @Nullable
    private Map<CharSequence, Object> withRetainedStereotypes(AnnotationValue<?> annotationValue, Set<String> enclosing) {
        String annotationName = annotationValue.getAnnotationName();
        if (!enclosing.add(annotationName)) {
            return null;
        }
        try {
            Map<CharSequence, Object> values = null;
            List<AnnotationValue<?>> stereotypes = annotationValue.getStereotypes();
            // The annotations of a retained tree were retained, and are again, without the marker that retained them
            List<AnnotationValue<?>> retainedTree = retainedTree(annotationValue);
            if (stereotypes == null) {
                stereotypes = computeStereotypes(annotationValue);
            } else if (retainedTree.isEmpty()) {
                stereotypes = processProvidedStereotypes(annotationValue, stereotypes);
            }
            List<AnnotationValue<?>> retained = new ArrayList<>(stereotypes.size());
            for (AnnotationValue<?> stereotype : stereotypes) {
                if (!RETAINABLE.equals(stereotype.getAnnotationName())
                    && (retainedTree.contains(stereotype) || isRetainable(stereotype))) {
                    retained.add(retainedValue(stereotype, enclosing));
                }
            }
            if (!retained.isEmpty()) {
                values = new LinkedHashMap<>(annotationValue.getValues());
                values.put(AnnotationUtil.STEREOTYPES_MEMBER, retained.toArray(AnnotationValue[]::new));
            }
            for (Map.Entry<CharSequence, Object> entry : annotationValue.getValues().entrySet()) {
                Object member = entry.getValue();
                Object retainedMember = retainedMember(member, enclosing);
                if (retainedMember != member) {
                    if (values == null) {
                        values = new LinkedHashMap<>(annotationValue.getValues());
                    }
                    values.put(entry.getKey(), retainedMember);
                }
            }
            return values;
        } finally {
            enclosing.remove(annotationName);
        }
    }

    /**
     * A member value with the annotations it holds retained.
     *
     * @param member    The member value
     * @param enclosing The names of the enclosing annotations
     * @return The retained member value, or the given one when nothing is retained
     */
    private Object retainedMember(Object member, Set<String> enclosing) {
        if (member instanceof AnnotationValue<?> nested) {
            return retainedValue(nested, enclosing);
        }
        if (member instanceof AnnotationValue<?>[] nestedValues) {
            AnnotationValue<?>[] retained = null;
            for (int i = 0; i < nestedValues.length; i++) {
                AnnotationValue<?> nested = retainedValue(nestedValues[i], enclosing);
                if (nested != nestedValues[i]) {
                    if (retained == null) {
                        retained = Arrays.copyOf(nestedValues, nestedValues.length);
                    }
                    retained[i] = nested;
                }
            }
            return retained == null ? member : retained;
        }
        return member;
    }

    private AnnotationValue<?> retainedValue(AnnotationValue<?> annotationValue, Set<String> enclosing) {
        Map<CharSequence, Object> values = withRetainedStereotypes(annotationValue, enclosing);
        if (values == null && annotationValue.getStereotypes() == null) {
            return annotationValue;
        }
        return new AnnotationValue<>(
            annotationValue.getAnnotationName(),
            values == null ? annotationValue.getValues() : values,
            annotationValue.getDefaultValues(),
            annotationValue.getRetentionPolicy(),
            null
        );
    }

    /**
     * The stereotypes of an annotation that was not processed as an occurrence of its own, such as one held by a
     * member, computed as {@link #processAnnotation(ProcessingContext, ProcessedAnnotation)} computes them: from
     * the annotation type, with the aliases of the annotation applied. An annotation type whose stereotypes were
     * found to retain nothing is not computed again.
     *
     * @param annotationValue The annotation value
     * @return The stereotypes
     */
    private List<AnnotationValue<?>> computeStereotypes(AnnotationValue<?> annotationValue) {
        String annotationName = annotationValue.getAnnotationName();
        if (Boolean.FALSE.equals(retainingAnnotationTypes.get(annotationName))) {
            return List.of();
        }
        ProcessedAnnotation processedAnnotation = addDefaults(toReadProcessedAnnotation(annotationValue));
        if (processedAnnotation.annotationType == null) {
            return List.of();
        }
        List<IntroducedAlias> introducedAliases = new ArrayList<>(3);
        processedAnnotation = processAliases(processedAnnotation, introducedAliases);
        ProcessingContext context = new ProcessingContext(getVisitorContext()).withParent(annotationValue);
        List<AnnotationValue<?>> computed = addStereotypes(context, processedAnnotation, false, introducedAliases)
            .getAnnotationValue()
            .getStereotypes();
        List<AnnotationValue<?>> stereotypes = computed == null ? List.of() : computed;
        // Decided from the computed tree, as for an occurrence declared on an element: the metadata of the
        // annotation type is not reliably resolved by name in every implementation
        retainingAnnotationTypes.computeIfAbsent(annotationName, name -> containsRetainable(stereotypes));
        return stereotypes;
    }

    /**
     * The stereotypes set on an annotation value outside the processing of its type, such as the ones a remapper
     * sets on the annotations held by a container, with each one that carries no stereotypes of its own processed as
     * a stereotype declared on the annotation type is: its own stereotypes computed and the mappers, remappers and
     * transformers applied, which is what makes an annotation like a validation constraint retainable. An annotation
     * whose processed occurrence retains nothing is kept as it was set, and is not processed again.
     *
     * @param annotationValue The annotation value
     * @param stereotypes     The stereotypes set on it
     * @return The stereotypes, the ones that retain something processed
     */
    private List<AnnotationValue<?>> processProvidedStereotypes(AnnotationValue<?> annotationValue,
                                                                List<AnnotationValue<?>> stereotypes) {
        List<AnnotationValue<?>> processed = null;
        for (int i = 0; i < stereotypes.size(); i++) {
            AnnotationValue<?> stereotype = stereotypes.get(i);
            String stereotypeName = stereotype.getAnnotationName();
            List<AnnotationValue<?>> occurrences = null;
            if (stereotype.getStereotypes() == null
                && !RETAINABLE.equals(stereotypeName)
                && !Boolean.FALSE.equals(retainingOccurrences.get(stereotypeName))) {
                ProcessingContext context = new ProcessingContext(getVisitorContext()).withParent(annotationValue);
                List<AnnotationValue<?>> processedOccurrences = processAnnotation(context, toReadProcessedAnnotation(stereotype))
                    .<AnnotationValue<?>>map(ProcessedAnnotation::getAnnotationValue)
                    .toList();
                boolean retaining = containsRetainable(processedOccurrences);
                retainingOccurrences.putIfAbsent(stereotypeName, retaining);
                if (retaining) {
                    occurrences = processedOccurrences;
                }
            }
            if (occurrences != null) {
                if (processed == null) {
                    processed = new ArrayList<>(stereotypes.subList(0, i));
                }
                processed.addAll(occurrences);
            } else if (processed != null) {
                processed.add(stereotype);
            }
        }
        return processed == null ? stereotypes : processed;
    }

    /**
     * An annotation value to process, with the native type the annotation was read with, which is the one an
     * occurrence declared on an element is processed with; resolving it by name gives another view of the type in
     * some implementations.
     *
     * @param annotationValue The annotation value
     * @return The processed annotation
     */
    private ProcessedAnnotation toReadProcessedAnnotation(AnnotationValue<?> annotationValue) {
        T readType = processedAnnotationTypes.get(annotationValue.getAnnotationName());
        return readType == null ? toProcessedAnnotation(annotationValue) : new ProcessedAnnotation(readType, annotationValue);
    }

    private static boolean containsRetainable(List<AnnotationValue<?>> stereotypes) {
        for (AnnotationValue<?> stereotype : stereotypes) {
            List<AnnotationValue<?>> nested = stereotype.getStereotypes();
            if (RETAINABLE.equals(stereotype.getAnnotationName()) || nested != null && containsRetainable(nested)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Find the repeatable container for given annotation type.
     * @param annotationName The repeatable annotation
     * @return The repeatable container if exists
     */
    @Nullable
    protected String findRepeatableContainerNameForType(String annotationName) {
        T annotationMirror = getAnnotationMirror(annotationName).orElse(null);
        return annotationMirror != null ? getRepeatableContainerNameForType(annotationMirror) : null;
    }

    /**
     * Is the given annotation excluded for the specified element.
     *
     * @param element        The element
     * @param annotationName The annotation name
     * @return True if it is excluded
     */
    protected boolean isExcludedAnnotation(T element, String annotationName) {
        return AnnotationUtil.INTERNAL_ANNOTATION_NAMES.contains(annotationName);
    }

    private List<ProcessedAnnotation> getAddedStereotypes(ProcessingContext context,
                                                          @Nullable T element) {
        if (element == null) {
            return List.of();
        }
        CachedAnnotationMetadata modifiedStereotypes = findMutated(getTypeCacheKey(element));
        if (modifiedStereotypes == null || modifiedStereotypes.isEmpty() || !modifiedStereotypes.isMutated()) {
            return List.of();
        }
        return Stream.concat(
                modifiedStereotypes.getStereotypeAnnotationNames().stream().flatMap(stereotypeName -> {
                    final AnnotationValue<Annotation> a = withoutRetainedStereotypes(modifiedStereotypes.getAnnotation(stereotypeName));
                    if (a == null) {
                        return Stream.of();
                    }
                    AnnotationValue<?> parent = null;
                    final List<String> stereotypeParents = modifiedStereotypes.getAnnotationNamesByStereotype(stereotypeName);
                    for (String stereotype : stereotypeParents) {
                        AnnotationValue<Annotation> annotationValue = AnnotationValue.builder(stereotype).build();
                        if (parent == null) {
                            parent = annotationValue;
                        } else {
                            parent = parent.mutate().stereotype(annotationValue).build();
                        }
                    }
                    if (parent == null) {
                        return processAnnotation(
                                context.withParents(stereotypeParents),
                                toProcessedAnnotation(a)
                        );
                    } else {
                        return processAnnotation(
                                context.withParents(stereotypeParents),
                                toProcessedAnnotation(parent.mutate().stereotype(a).build())
                        );
                    }

                }),
                modifiedStereotypes.getAnnotationNames().stream().flatMap(annotationName -> {
                    AnnotationValue<Annotation> a = withoutRetainedStereotypes(modifiedStereotypes.getAnnotation(annotationName));
                    if (a == null) {
                        return Stream.empty();
                    }
                    return processAnnotation(
                            context,
                            toProcessedAnnotation(a)
                    );
                })
        ).toList();
    }

    /**
     * The annotation without the occurrences retained in the reserved {@link AnnotationUtil#STEREOTYPES_MEMBER}
     * member. An annotation read back out of stored metadata to be processed again carries the retained tree,
     * which is only the {@link Retainable} part of the closure; leaving it in place would present that part as
     * the whole set of stereotypes the annotation was written with, and everything else it composes would be
     * dropped from the metadata it is being added to. The closure is computed again, and retained again, from
     * the annotation type.
     *
     * @param annotationValue The annotation value, or {@code null}
     * @return The annotation value with no stereotypes, or {@code null} when none was given
     */
    @Nullable
    private AnnotationValue<Annotation> withoutRetainedStereotypes(@Nullable AnnotationValue<Annotation> annotationValue) {
        if (annotationValue == null || annotationValue.getStereotypes() == null) {
            return annotationValue;
        }
        return new AnnotationValue<>(
            annotationValue.getAnnotationName(),
            annotationValue.getValues(),
            annotationValue.getDefaultValues(),
            annotationValue.getRetentionPolicy(),
            null
        );
    }

    private <K> List<K> eliminateProcessed(ProcessingContext context, @Nullable List<K> visitors) {
        if (visitors == null) {
            return Collections.emptyList();
        }
        return visitors.stream().filter(v -> !context.processedVisitors.contains(v.getClass())).toList();
    }

    private Stream<ProcessedAnnotation> processAnnotationRemappers(ProcessingContext context,
                                                                   ProcessedAnnotation processedAnnotation) {
        AnnotationValue<?> annotationValue = processedAnnotation.getAnnotationValue();
        String packageName = NameUtils.getPackageName(annotationValue.getAnnotationName());
        List<AnnotationRemapper> annotationRemappers = getAnnotationRemappers(packageName);
        annotationRemappers = eliminateProcessed(context, annotationRemappers);
        return remapAnnotation(
                context,
                processedAnnotation,
                annotationValue,
                annotationRemappers.iterator()
        );
    }

    private Stream<ProcessedAnnotation> remapAnnotation(ProcessingContext context,
                                                        ProcessedAnnotation processedAnnotation,
                                                        AnnotationValue<?> annotationValue,
                                                        Iterator<AnnotationRemapper> remappers) {
        if (!remappers.hasNext()) {
            return Stream.of(processedAnnotation);
        }
        AnnotationRemapper annotationRemapper = remappers.next();
        ProcessingContext newContext = context.withProcessedVisitor(annotationRemapper.getClass());
        List<AnnotationValue<?>> annotationValues = annotationRemapper.remap(annotationValue, context.visitorContext);
        return annotationValues.stream().flatMap(newAnnotationValue -> {
            if (newAnnotationValue == annotationValue) {
                // Value didn't change, continue with other remappers
                return remapAnnotation(newContext, processedAnnotation, annotationValue, remappers);
            }
            if (annotationValue.getAnnotationName().equals(newAnnotationValue.getAnnotationName())) {
                // Retain the same value native element
                return processAnnotation(newContext, processedAnnotation.withAnnotationValue(newAnnotationValue));
            }
            return processAnnotation(newContext, toProcessedAnnotation(newAnnotationValue));
        });
    }

    private <K extends Annotation> Stream<ProcessedAnnotation> processAnnotationTransformers(ProcessingContext context,
                                                                                             ProcessedAnnotation processedAnnotation) {
        AnnotationValue<K> annotationValue = (AnnotationValue<K>) processedAnnotation.getAnnotationValue();
        List<AnnotationTransformer<K>> annotationTransformers = getAnnotationTransformers(annotationValue.getAnnotationName());
        annotationTransformers = eliminateProcessed(context, annotationTransformers);
        if (CollectionUtils.isEmpty(annotationTransformers)) {
            return Stream.of(processedAnnotation);
        }
        Iterator<AnnotationTransformer<K>> transformers = annotationTransformers.iterator();
        return transformAnnotation(context, processedAnnotation, annotationValue, transformers);
    }

    private <K extends Annotation> Stream<ProcessedAnnotation> transformAnnotation(ProcessingContext context,
                                                                                   ProcessedAnnotation processedAnnotation,
                                                                                   AnnotationValue<K> annotationValue,
                                                                                   Iterator<AnnotationTransformer<K>> transformers) {
        if (!transformers.hasNext()) {
            return Stream.of(processedAnnotation);
        }
        AnnotationTransformer<K> annotationTransformer = transformers.next();
        ProcessingContext newContext = context.withProcessedVisitor(annotationTransformer.getClass());
        List<AnnotationValue<?>> transform = annotationTransformer.transform(annotationValue, context.visitorContext);
        return transform.stream().flatMap(newAnnotationValue -> {
            if (newAnnotationValue == annotationValue) {
                // Value didn't change, continue with other transformers
                return transformAnnotation(newContext, processedAnnotation, annotationValue, transformers);
            }
            if (annotationValue.getAnnotationName().equals(newAnnotationValue.getAnnotationName())) {
                // Retain the same value native element
                return processAnnotation(newContext, processedAnnotation.withAnnotationValue(newAnnotationValue));
            }
            return processAnnotation(newContext, toProcessedAnnotation(newAnnotationValue));
        });
    }

    private <K extends Annotation> Stream<ProcessedAnnotation> processAnnotationMappers(ProcessingContext context,
                                                                                        ProcessedAnnotation processedAnnotation) {
        AnnotationValue<K> annotationValue = (AnnotationValue<K>) processedAnnotation.getAnnotationValue();
        List<AnnotationMapper<K>> mappers = getAnnotationMappers(annotationValue.getAnnotationName());
        mappers = eliminateProcessed(context, mappers);
        if (CollectionUtils.isEmpty(mappers)) {
            return Stream.of(processedAnnotation);
        }
        return mappers.stream().flatMap(mapper -> {
            Stream<ProcessedAnnotation> mappedAnnotationsStream;
            ProcessingContext newContext = context.withProcessedVisitor(mapper.getClass());
            List<AnnotationValue<?>> mappedToAnnotationValues = mapper.map(annotationValue, context.visitorContext);
            if (mappedToAnnotationValues == null) {
                mappedAnnotationsStream = Stream.empty();
            } else {
                mappedAnnotationsStream = mappedToAnnotationValues
                        .stream()
                        .filter(newAnnotationValue -> newAnnotationValue != annotationValue)
                        .flatMap(newAnnotationValue -> processAnnotation(newContext, toProcessedAnnotation(newAnnotationValue)));
            }
            return Stream.concat(
                    Stream.of(processedAnnotation), // Mapper retains the original value
                    mappedAnnotationsStream
            );
        });
    }

    private ProcessedAnnotation toProcessedAnnotation(AnnotationValue<?> av) {
        String annotationName = av.getAnnotationName();
        T annotationType = getAnnotationMirror(annotationName)
            // An annotation type seen with its native element earlier in the processing, for the implementations
            // that cannot resolve an annotation type from its name
            .orElseGet(() -> processedAnnotationTypes.get(annotationName));
        return new ProcessedAnnotation(annotationType, av);
    }

    private static void recordAnyMutation() {
        MUTATIONS.get().any = true;
    }

    private static void recordMutation(Object mutationKey, CachedAnnotationMetadata metadata) {
        Mutations mutations = MUTATIONS.get();
        mutations.metadata.putIfAbsent(mutationKey, metadata);
        mutations.anyRecorded = true;
    }

    /**
     * Used to clear mutated metadata at the end of a compilation cycle.
     */
    @Internal
    public static void clearMutated() {
        MUTATIONS.reset();
    }

    /**
     * Used to clear mutated metadata at the end of a compilation cycle.
     * @param key The mutated annotation metadata to remove
     */
    @Internal
    public static void clearMutated(Object key) {
        Map<Object, CachedAnnotationMetadata> mutated = MUTATIONS.get().metadata;
        mutated.remove(key);
        Set<Object> keys = new HashSet<>(mutated.keySet());
        for (Object cachedKey : keys) {
            if (cachedKey instanceof Iterable<?> iterable) {
                for (Object object : iterable) {
                    if (key.equals(object)) {
                        mutated.remove(cachedKey);
                    }
                }
            }
        }
    }

    /**
     * Forgets the annotation types remembered during the processing, which are the fallback used to derive the
     * aliases of an annotation the retained tree holds and to decide whether one is {@link Retainable}.
     *
     * <p>An implementation that rebuilds its builder for every processing round need not call this. One that
     * reuses a builder across rounds has to call it at the boundary: the entries are native elements of the
     * session that has ended, and the map is keyed by annotation name, so a later round would hit and be handed
     * a dead element rather than miss.</p>
     */
    @Internal
    public void clearProcessedAnnotationTypes() {
        processedAnnotationTypes.clear();
        retainingAnnotationTypes.clear();
        retainingOccurrences.clear();
    }

    /**
     * Used to clear caches at the end of a compilation cycle.
     */
    @Internal
    public static void clearCaches() {
        ANNOTATION_DEFAULTS.reset();
    }

    /**
     * This is used for testing scenarios only where annotation metadata
     * is created without bean creation. It is needed because at compile time
     * there are no defaults added via DefaultAnnotationMetadata.
     */
    @Internal
    public static void copyToRuntime() {
        ANNOTATION_DEFAULTS.get().forEach(DefaultAnnotationMetadata::registerAnnotationDefaults);
    }

    /**
     * @return Additional mapped annotation names
     */
    @Internal
    public static Set<String> getMappedAnnotationNames() {
        return CollectionUtils.concat(ANNOTATION_MAPPERS.keySet(), ANNOTATION_TRANSFORMERS.keySet());
    }

    /**
     * @return Additional mapped annotation names
     */
    @Internal
    public static Set<String> getMappedAnnotationPackages() {
        return ANNOTATION_REMAPPERS.keySet();
    }

    /**
     * Annotate an existing annotation metadata object.
     *
     * @param annotationMetadata The annotation metadata
     * @param annotationValue    The annotation value
     * @param <A2>               The annotation type
     * @return The mutated metadata
     */
    public <A2 extends Annotation> AnnotationMetadata annotate(AnnotationMetadata annotationMetadata,
                                                               AnnotationValue<A2> annotationValue) {
        return modify(annotationMetadata, metadata -> {
            addAnnotations(
                    metadata,
                    Stream.of(toProcessedAnnotation(annotationValue)).map(this::addDefaults),
                    true,
                    false
            );
        });
    }

    /**
     * Removes an annotation from the given annotation metadata.
     *
     * @param annotationMetadata The annotation metadata
     * @param annotationType     The annotation type
     * @return The updated metadata
     * @since 3.0.0
     */
    public AnnotationMetadata removeAnnotation(AnnotationMetadata annotationMetadata,
                                               String annotationType) {
        return modify(annotationMetadata, metadata -> {
            String container = metadata.findRepeatableAnnotation(annotationType)
                .orElseGet(() -> findRepeatableContainerNameForType(annotationType));
            if (container != null) {
                metadata.removeAnnotation(container);
            }
            metadata.removeAnnotation(annotationType);
        });
    }

    /**
     * Removes an annotation from the given annotation metadata.
     *
     * @param annotationMetadata The annotation metadata
     * @param annotationType     The annotation type
     * @return The updated metadata
     * @since 3.0.0
     */
    public AnnotationMetadata removeStereotype(AnnotationMetadata annotationMetadata,
                                               String annotationType) {
        return modify(annotationMetadata, metadata -> {
            String container = metadata.findRepeatableAnnotation(annotationType)
                .orElseGet(() -> findRepeatableContainerNameForType(annotationType));
            if (container != null) {
                metadata.removeStereotype(container);
            }
            metadata.removeStereotype(annotationType);
        });
    }

    /**
     * Removes an annotation from the metadata for the given predicate.
     *
     * @param annotationMetadata The annotation metadata
     * @param predicate          The predicate
     * @param <T1>               The annotation type
     * @return The potentially modified metadata
     */
    public <T1 extends Annotation> AnnotationMetadata removeAnnotationIf(AnnotationMetadata annotationMetadata,
                                                                         Predicate<AnnotationValue<T1>> predicate) {
        return modify(annotationMetadata, metadata -> metadata.removeAnnotationIf(predicate));
    }

    private AnnotationMetadata modify(AnnotationMetadata annotationMetadata, Consumer<MutableAnnotationMetadata> consumer) {
        final boolean isHierarchy = annotationMetadata instanceof AnnotationMetadataHierarchy;
        AnnotationMetadata declaredMetadata = annotationMetadata;
        if (isHierarchy) {
            declaredMetadata = annotationMetadata.getDeclaredMetadata();
        }
        MutableAnnotationMetadata mutableAnnotationMetadata;
        if (declaredMetadata == AnnotationMetadata.EMPTY_METADATA) {
            mutableAnnotationMetadata = new MutableAnnotationMetadata();
        } else if (declaredMetadata instanceof MutableAnnotationMetadata mutable) {
            mutableAnnotationMetadata = mutable;
        } else if (declaredMetadata instanceof DefaultAnnotationMetadata) {
            mutableAnnotationMetadata = MutableAnnotationMetadata.of(declaredMetadata);
        } else {
            throw new IllegalStateException("Unrecognized annotation metadata: " + annotationMetadata);
        }
        consumer.accept(mutableAnnotationMetadata);
        if (isHierarchy) {
            return ((AnnotationMetadataHierarchy) annotationMetadata).createSibling(mutableAnnotationMetadata);
        }
        return mutableAnnotationMetadata;
    }

    /**
     * The context of the annotation processing.
     *
     * @param visitorContext    The visitor context
     * @param parentAnnotations The parent annotations
     * @param processedVisitors The processed visitors
     * @param repeatableToContainer The repeatable to container
     * @since 4.0.0
     */
    private record ProcessingContext(VisitorContext visitorContext,
                                     Set<String> parentAnnotations,
                                     Set<Class<?>> processedVisitors,
                                     Map<String, String> repeatableToContainer) {

        ProcessingContext(VisitorContext visitorContext) {
            this(visitorContext, Collections.emptySet(), Collections.emptySet(), new HashMap<>());
        }

        boolean isProcessed(AnnotationValue<?> annotationValue) {
            return parentAnnotations.contains(annotationValue.getAnnotationName());
        }

        ProcessingContext withParent(AnnotationValue<?> parent) {
            Set<String> parents = CollectionUtils.concat(parentAnnotations, parent.getAnnotationName());
            return new ProcessingContext(visitorContext, Collections.unmodifiableSet(parents), processedVisitors, repeatableToContainer);
        }

        ProcessingContext withParents(List<String> newParents) {
            Set<String> parents = CollectionUtils.concat(parentAnnotations, newParents);
            return new ProcessingContext(visitorContext, Collections.unmodifiableSet(parents), processedVisitors, repeatableToContainer);
        }

        public ProcessingContext withProcessedVisitor(Class<?> processedVisitor) {
            Set<Class<?>> visitors = CollectionUtils.concat(processedVisitors, processedVisitor);
            return new ProcessingContext(visitorContext, parentAnnotations, Collections.unmodifiableSet(visitors), repeatableToContainer);
        }
    }

    /**
     * Simple tuple object combining the annotation value plus the native annotation type.
     * NOTE: Some implementation like Groovy don't return correct annotation native type with type hierarchies.
     * We need to carry the provided type.
     *
     * @since 4.0.0
     */
    private final class ProcessedAnnotation {
        @Nullable
        private final T annotationType;
        private final AnnotationValue<?> annotationValue;
        private final boolean nonBindingResolved;

        private ProcessedAnnotation(@Nullable T annotationType,
                                    AnnotationValue<?> annotationValue) {
            this(annotationType, annotationValue, false);
        }

        private ProcessedAnnotation(@Nullable T annotationType,
                                    AnnotationValue<?> annotationValue,
                                    boolean nonBindingResolved) {
            this.annotationType = annotationType;
            this.annotationValue = annotationValue;
            this.nonBindingResolved = nonBindingResolved;
            if (annotationType != null) {
                processedAnnotationTypes.putIfAbsent(annotationValue.getAnnotationName(), annotationType);
            }
        }

        public ProcessedAnnotation withNonBindingResolved() {
            return nonBindingResolved ? this : new ProcessedAnnotation(annotationType, annotationValue, true);
        }

        public ProcessedAnnotation withAnnotationValue(AnnotationValue<?> annotationValue) {
            return new ProcessedAnnotation(annotationType, annotationValue, false);
        }

        public ProcessedAnnotation withAnnotationType(@Nullable T annotationType) {
            return new ProcessedAnnotation(annotationType, annotationValue, nonBindingResolved);
        }

        public ProcessedAnnotation mutateAnnotationValue(Function<AnnotationValueBuilder<?>, AnnotationValueBuilder<?>> fn) {
            return new ProcessedAnnotation(annotationType, fn.apply(annotationValue.mutate()).build(), nonBindingResolved);
        }

        @Nullable
        public T getAnnotationType() {
            return annotationType;
        }

        public AnnotationValue<?> getAnnotationValue() {
            return annotationValue;
        }

    }

    /**
     * An annotation introduced by an alias, together with the occurrence index of the aliased
     * repeatable annotation ({@link AliasFor#index()}).
     */
    @SuppressWarnings("java:S6206") // cannot be a record: ProcessedAnnotation is an inner class of the generic builder and unavailable in a static context
    private final class IntroducedAlias {
        private final ProcessedAnnotation annotation;
        private final int index;

        private IntroducedAlias(ProcessedAnnotation annotation, int index) {
            this.annotation = annotation;
            this.index = index;
        }

        public ProcessedAnnotation getAnnotation() {
            return annotation;
        }

        public int getIndex() {
            return index;
        }
    }

    /**
     * The caching entry.
     *
     * @author Denis Stepanov
     * @since 4.0.0
     */
    public interface CachedAnnotationMetadata extends AnnotationMetadataDelegate {

        /**
         * @return annotation metadata in the cache or empty
         */
        @Override
        AnnotationMetadata getAnnotationMetadata();

        /**
         * @return Is mutated?
         */
        boolean isMutated();

        /**
         * Modify the annotation metadata in the cache.
         *
         * @param annotationMetadata new value
         */
        void update(AnnotationMetadata annotationMetadata);

        /**
         * @return Was the metadata cleared by a previous processor.
         */
        boolean wasCleared();

        /**
         * Mark as cleared.
         */
        void markCleared();

    }

    /**
     * Key used to reference mutated metadata. The first element is the type the entry belongs to (the owning type
     * for a method, the declaring type for a field) so that {@link #clearMutated(Object)} can drop the entry when
     * that type is cleared.
     *
     * @param type The type the entry belongs to
     * @param e2   The element 2
     * @param <T>  the element type
     */
    @Internal
    private record Key2<T>(T type, T e2) implements Iterable<T> {
        @Override
        public Iterator<T> iterator() {
            return List.of(type, e2).iterator();
        }
    }

    /**
     * Key used to reference mutated metadata. The first element is the type the entry belongs to (the declaring
     * type for a parameter) so that {@link #clearMutated(Object)} can drop the entry when that type is cleared.
     *
     * @param type The type the entry belongs to
     * @param e2   The element 2
     * @param e3   The element 3
     * @param <T>  the element type
     */
    @Internal
    private record Key3<T>(T type, T e2, T e3) implements Iterable<T> {
        @Override
        public Iterator<T> iterator() {
            return List.of(type, e2, e3).iterator();
        }
    }

    /**
     * Key used to reference the metadata a member is mutated with for one owning type. The first element is the
     * owning type so that {@link #clearMutated(Object)} can drop the entry when that type is cleared.
     *
     * @param owningType The owning type
     * @param e2         The element 2
     * @param <T>        the element type
     */
    @Internal
    private record OwnerKey2<T>(T owningType, T e2) implements Iterable<T> {
        @Override
        public Iterator<T> iterator() {
            return List.of(owningType, e2).iterator();
        }
    }

    /**
     * Key used to reference the metadata a parameter is mutated with for one owning type. The first element is the
     * owning type so that {@link #clearMutated(Object)} can drop the entry when that type is cleared.
     *
     * @param owningType The owning type
     * @param e2         The element 2
     * @param e3         The element 3
     * @param <T>        the element type
     */
    @Internal
    private record OwnerKey3<T>(T owningType, T e2, T e3) implements Iterable<T> {
        @Override
        public Iterator<T> iterator() {
            return List.of(owningType, e2, e3).iterator();
        }
    }

    /**
     * The metadata of a member read through one owning type: the metadata mutated for the owning type when there
     * is one, otherwise the metadata shared by every owning type. The shared metadata is built when the entry is
     * looked up, while the element can still be read, and the metadata of the owning type is looked for until it
     * is found, as a mutation for the owning type can be made after the entry was looked up.
     */
    private final class OwnerCachedAnnotationMetadata implements CachedAnnotationMetadata {

        private final CachedAnnotationMetadata shared;
        private final Object ownerKey;
        private final boolean ownerMutation;
        @Nullable
        private CachedAnnotationMetadata owned;
        @Nullable
        private Object ownerMutationKey;
        private boolean ownerMutationKeyResolved;

        OwnerCachedAnnotationMetadata(Object sharedKey, Object ownerKey, T element, boolean ownerMutation) {
            this.shared = lookupOrBuild(sharedKey, element);
            this.ownerKey = ownerKey;
            this.ownerMutation = ownerMutation;
        }

        private CachedAnnotationMetadata current() {
            if (owned == null) {
                Mutations mutations = MUTATIONS.get();
                owned = mutations.metadata.get(ownerKey);
                if (owned == null && mutations.anyRecorded) {
                    owned = findRecordedMutation(ownerKey, ownerMutationKey());
                }
            }
            return owned != null ? owned : shared;
        }

        @Nullable
        private Object ownerMutationKey() {
            if (!ownerMutationKeyResolved) {
                ownerMutationKey = getMutationKey(ownerKey);
                ownerMutationKeyResolved = true;
            }
            return ownerMutationKey;
        }

        @Override
        public AnnotationMetadata getAnnotationMetadata() {
            return current().getAnnotationMetadata();
        }

        @Override
        public boolean isMutated() {
            return current().isMutated();
        }

        @Override
        public void update(AnnotationMetadata annotationMetadata) {
            if (ownerMutation && current() == shared) {
                DefaultCachedAnnotationMetadata entry = new DefaultCachedAnnotationMetadata(annotationMetadata, ownerKey);
                MUTATIONS.get().metadata.put(ownerKey, entry);
                owned = entry;
            }
            current().update(annotationMetadata);
        }

        @Override
        public boolean wasCleared() {
            return current().wasCleared();
        }

        @Override
        public void markCleared() {
            current().markCleared();
        }
    }

    private final class DefaultCachedAnnotationMetadata implements CachedAnnotationMetadata {
        @Nullable
        private AnnotationMetadata annotationMetadata;
        private final Object cacheKey;
        @Nullable
        private Object mutationKey;
        private boolean mutationKeyResolved;
        private boolean isMutated;
        private boolean cleared;

        /**
         * @param annotationMetadata The metadata
         * @param cacheKey           The cache key used to lazily compute the mutation key if updated
         */
        DefaultCachedAnnotationMetadata(AnnotationMetadata annotationMetadata, Object cacheKey) {
            if (annotationMetadata instanceof AbstractAnnotationMetadataBuilder.CachedAnnotationMetadata) {
                throw new IllegalStateException();
            }
            this.annotationMetadata = annotationMetadata;
            this.cacheKey = cacheKey;
        }

        @Override
        public boolean isMutated() {
            return isMutated;
        }

        @Override
        public AnnotationMetadata getAnnotationMetadata() {
            if (annotationMetadata == null || annotationMetadata.isEmpty()) {
                return AnnotationMetadata.EMPTY_METADATA;
            }
            return annotationMetadata;
        }

        @Override
        public void update(AnnotationMetadata annotationMetadata) {
            if (annotationMetadata instanceof AbstractAnnotationMetadataBuilder.CachedAnnotationMetadata) {
                throw new IllegalStateException();
            }
            this.annotationMetadata = annotationMetadata;
            isMutated = true;
            recordAnyMutation();
            if (!mutationKeyResolved) {
                mutationKey = getMutationKey(cacheKey);
                mutationKeyResolved = true;
            }
            if (mutationKey != null) {
                recordMutation(mutationKey, this);
            }
        }

        /**
         * The metadata the build of the element completed with. A mutation made while the build was in progress,
         * through the entry already cached, replaced the metadata the element was being built with, and is kept.
         *
         * @param annotationMetadata The built metadata
         */
        void built(AnnotationMetadata annotationMetadata) {
            if (!isMutated) {
                this.annotationMetadata = annotationMetadata;
            }
        }

        @Override
        public boolean wasCleared() {
            return cleared;
        }

        @Override
        public void markCleared() {
            this.cleared = true;
        }
    }

    /**
     * The annotation metadata built and changed in a compilation.
     */
    private static final class Mutations {
        private final Map<Object, CachedAnnotationMetadata> metadata = new HashMap<>(100);
        private boolean anyRecorded;
        private boolean any;
    }

}

/*
 * Copyright 2017-2025 original authors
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
package io.micronaut.context.beans;

import io.micronaut.context.BeanContext;
import io.micronaut.context.BeanContextConfiguration;
import io.micronaut.context.BeanDefinitionsProvider;
import io.micronaut.context.BeanResolutionCustomizer;
import io.micronaut.context.BeanResolutionContext;
import io.micronaut.context.DisabledBean;
import io.micronaut.context.Qualifier;
import io.micronaut.context.RuntimeBeanDefinition;
import io.micronaut.context.annotation.Replaces;
import io.micronaut.context.event.ApplicationEventListener;
import io.micronaut.context.event.BeanCreatedEventListener;
import io.micronaut.context.event.BeanDestroyedEventListener;
import io.micronaut.context.event.BeanInitializedEventListener;
import io.micronaut.context.event.BeanPreDestroyEventListener;
import io.micronaut.core.annotation.AnnotationUtil;
import io.micronaut.core.annotation.Internal;
import org.jspecify.annotations.Nullable;
import io.micronaut.core.convert.ConversionService;
import io.micronaut.core.convert.TypeConverter;
import io.micronaut.core.convert.TypeConverterRegistrar;
import io.micronaut.core.io.ResourceLoader;
import io.micronaut.core.reflect.ReflectionUtils;
import io.micronaut.core.type.Argument;
import io.micronaut.core.util.CollectionUtils;
import io.micronaut.core.util.StringUtils;
import io.micronaut.inject.BeanConfiguration;
import io.micronaut.inject.BeanDefinition;
import io.micronaut.inject.BeanDefinitionReference;
import io.micronaut.inject.QualifiedBeanType;
import jakarta.inject.Singleton;

import java.lang.annotation.Annotation;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReferenceFieldUpdater;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * The default implementation of {@link BeanDefinitionService}.
 *
 * @author Denis Stepanov
 * @since 5.0
 */
@Internal
public final class DefaultBeanDefinitionService implements BeanDefinitionService {

    private static final List<Class<?>> KNOWN_INDEX_TYPES = List.of(
        ResourceLoader.class,
        TypeConverter.class,
        TypeConverterRegistrar.class,
        ApplicationEventListener.class,
        BeanCreatedEventListener.class,
        BeanInitializedEventListener.class,
        BeanPreDestroyEventListener.class,
        BeanDestroyedEventListener.class,
        ConversionService.class
    );

    private final String[] eagerInitStereotypes;
    private final boolean eagerInitStereotypesPresent;
    private final boolean eagerInitSingletons;

    /**
     * The disabled beans with the reasons they are disabled, in the order they were first tracked. A set, as a
     * condition that fails again, for a definition evaluated more than once, tracks the same bean with the same
     * reasons again: appending those would grow this without bound. Guarded by itself.
     */
    private final Set<DisabledBean<?>> disabledBeans = new LinkedHashSet<>();

    private static final Function<Class<?>, List<BeanDefinitionProducer>> COMPUTE_INDEXES_FN = new Function<Class<?>, List<BeanDefinitionProducer>>() {
        // Keep an anonymous class for performance
        @Override
        public List<BeanDefinitionProducer> apply(Class<?> indexedType) {
            return new ArrayList<>(20);
        }
    };

    // The index of a running context is appended to by registerSingleton, from the caller's thread, while
    // lookups iterate it. Published index lists are therefore copy on write, as all and disabledBeans are.
    // The index is built with the plain lists above and converted once, in createBeans: building a
    // copy-on-write list by repeated add would copy the array on every bean.
    private static final Function<Class<?>, List<BeanDefinitionProducer>> COMPUTE_PUBLISHED_INDEXES_FN = new Function<Class<?>, List<BeanDefinitionProducer>>() {
        // Keep an anonymous class for performance
        @Override
        public List<BeanDefinitionProducer> apply(Class<?> indexedType) {
            return new CopyOnWriteArrayList<>();
        }
    };

    private final BeanDefinitionsProvider beanDefinitionReferencesProvider;
    @Nullable
    private final Predicate<QualifiedBeanType<?>> beansPredicate;
    @Nullable
    private final Predicate<BeanConfiguration> beanConfigurationsPredicate;

    private final ClassLoader classLoader;
    @Nullable
    private Beans beans;

    /**
     * The producers of {@link #beans}, keyed by the definition name their reference reports. Built on the first
     * lookup by definition class and dropped as soon as the producers are rebuilt, which the {@link Beans} the
     * index was built from detects. Only a {@link io.micronaut.context.RuntimeBeanDefinition} is added to a live
     * {@code Beans}, and the name it generates is never a compiled definition class name, so an index built
     * before such an addition cannot answer a lookup wrongly.
     */
    @Nullable
    @SuppressWarnings("java:S3077")
    private volatile ProducersByDefinitionName producersByDefinitionName;

    /**
     * The producers of {@link #beans} whose reference declares {@link Replaces}, found on the first lookup that
     * needs them, with the number of producers they were found among: a {@link io.micronaut.context.RuntimeBeanDefinition}
     * added since is appended to the producers, which the count detects.
     */
    @Nullable
    @SuppressWarnings("java:S3077")
    private volatile ReplacingProducers replacingProducers;
    /**
     * Guards the publication of {@link #producersByDefinitionName} and {@link #replacingProducers} against {@link #reset()}.
     */
    private final Object lookupCachesLock = new Object();

    private final BeanResolutionCustomizer beanResolutionCustomizer;

    private final List<BeanDefinitionProducer> additionalBeanDefinitions = new ArrayList<>();
    private final List<BeanConfiguration> additionalBeanConfigurations = new ArrayList<>();

    /**
     * Creates a new bean definition service with the given configuration and the customizer serving the context.
     *
     * @param contextConfiguration The context configuration
     * @param beanResolutionCustomizer The bean resolution customizer of the context
     */
    public DefaultBeanDefinitionService(BeanContextConfiguration contextConfiguration, BeanResolutionCustomizer beanResolutionCustomizer) {
        Set<Class<? extends Annotation>> eagerInitAnnotated = contextConfiguration.getEagerInitAnnotated();
        List<String> configuredEagerSingletonAnnotations = new ArrayList<>(eagerInitAnnotated.size());
        for (Class<? extends Annotation> ann : eagerInitAnnotated) {
            configuredEagerSingletonAnnotations.add(ann.getName());
        }
        this.eagerInitStereotypes = configuredEagerSingletonAnnotations.toArray(StringUtils.EMPTY_STRING_ARRAY);
        this.eagerInitStereotypesPresent = !configuredEagerSingletonAnnotations.isEmpty();
        this.eagerInitSingletons = eagerInitStereotypesPresent && (configuredEagerSingletonAnnotations.contains(AnnotationUtil.SINGLETON) || configuredEagerSingletonAnnotations.contains(Singleton.class.getName()));
        this.beansPredicate = contextConfiguration.beansPredicate();
        this.beanConfigurationsPredicate = contextConfiguration.beanConfiguraionsPredicate();
        this.beanDefinitionReferencesProvider = contextConfiguration.getBeanDefinitionsProvider();
        this.beanResolutionCustomizer = Objects.requireNonNull(beanResolutionCustomizer, "Bean resolution customizer cannot be null");
        this.classLoader = contextConfiguration.getClassLoader();
        if (beans == null) {
            beans = createBeans(resolveBeanDefinitionReferences(), List.of());
        }
    }

    /**
     * Configures the context reading all bean definitions.
     */
    @Internal
    @Override
    public void initialize(BeanContext beanContext) {
        readBeanDefinitionReferences(beanContext);
        for (Class<?> indexType : KNOWN_INDEX_TYPES) {
            resolveTypeIndex(indexType);
        }
    }

    @Override
    public void registerConfiguration(BeanConfiguration configuration) {
        if (beanConfigurationsPredicate == null || beanConfigurationsPredicate.test(configuration)) {
            additionalBeanConfigurations.add(configuration);
        }
    }

    @Override
    public void addBeanDefinition(RuntimeBeanDefinition<?> definition) {
        Objects.requireNonNull(definition, "Bean definition cannot be null");
        BeanDefinitionProducer producer = new BeanDefinitionProducer(definition);
        if (beans == null) {
            additionalBeanDefinitions.add(producer);
        } else {
            addBeanDefinition(producer);
        }
    }

    private void addBeanDefinition(BeanDefinitionProducer producer) {
        BeanDefinitionReference<?> reference = producer.reference;
        if (reference == null) {
            return;
        }
        Beans loaded = requireBeans();
        loaded.all.add(producer);
        Class<?> beanType = reference.getBeanType();
        boolean beanTypeIndexAdded = false;
        Set<Class<?>> exposedTypes = reference.getExposedTypes();
        if (exposedTypes.isEmpty() && reference instanceof RuntimeBeanDefinition<?>) {
            // Without restricted exposed types the bean is a candidate for its whole hierarchy,
            // including index entries already created by earlier lookups
            exposedTypes = ReflectionUtils.getAllClassesInHierarchy(beanType);
        }
        for (Class<?> exposedType : exposedTypes) {
            resolveTypeIndex(loaded, exposedType).add(producer);
            if (beanType.equals(exposedType)) {
                beanTypeIndexAdded = true;
            }
        }
        if (!beanTypeIndexAdded) {
            resolveTypeIndex(loaded, beanType).add(producer);
        }
        for (Class<?> indexedType : reference.getIndexes()) {
            if (indexedType != beanType && !exposedTypes.contains(indexedType)) {
                resolveTypeIndex(loaded, indexedType).add(producer);
            }
        }
    }

    @Override
    public <B> Iterable<BeanDefinition<B>> getBeanDefinitions(BeanContext beanContext,
                                                              Argument<B> beanType,
                                                              @Nullable Predicate<BeanDefinitionReference<B>> refPredicate,
                                                              @Nullable Predicate<BeanDefinition<B>> defPredicate) {
        return getBeanDefinitions(resolveProducersForBeanType(beanType), beanContext, null, beanType, refPredicate, defPredicate);
    }

    @Override
    public List<BeanDefinitionReference<Object>> getBeanReferences() {
        if (beans == null) {
            return List.of();
        }
        List<BeanDefinitionProducer> all = beans.all;
        List<BeanDefinitionReference<Object>> references = new ArrayList<>(all.size());
        for (BeanDefinitionProducer producer : all) {
            BeanDefinitionReference<?> reference = producer.reference;
            if (reference != null) {
                references.add((BeanDefinitionReference<Object>) reference);
            }
        }
        return references;
    }

    @Override
    @Nullable
    public <T> BeanDefinition<T> findBeanDefinitionByDefinitionClass(BeanContext beanContext, Class<? extends BeanDefinition<T>> definitionClass) {
        Beans current = beans;
        if (current == null) {
            return null;
        }
        List<BeanDefinitionProducer> candidates = producersByDefinitionName(current).get(definitionClass.getName());
        if (candidates == null) {
            return null;
        }
        for (BeanDefinitionProducer producer : candidates) {
            // The name is only a cheap filter: two references can carry the same name across class loaders,
            // so keep looking until one of them loads as the requested class
            BeanDefinition<T> definition = producer.getDefinitionIfEnabled(beanContext, null, beanResolutionCustomizer, null, null, null);
            if (definition != null && definition.getClass() == definitionClass) {
                return definition;
            }
        }
        return null;
    }

    private Map<String, List<BeanDefinitionProducer>> producersByDefinitionName(Beans current) {
        ProducersByDefinitionName cached = producersByDefinitionName;
        if (cached != null && cached.beans == current) {
            return cached.index;
        }
        Map<String, List<BeanDefinitionProducer>> index = new HashMap<>();
        indexByDefinitionName(index, current.all);
        // A proxied bean is disabled in the main list and its target is kept apart, see createBeans
        indexByDefinitionName(index, current.proxyTargetBeans);
        synchronized (lookupCachesLock) {
            // not after a reset dropped the beans read, see reset
            if (beans == current) {
                producersByDefinitionName = new ProducersByDefinitionName(current, index);
            }
        }
        return index;
    }

    private static void indexByDefinitionName(Map<String, List<BeanDefinitionProducer>> index, List<BeanDefinitionProducer> producers) {
        for (BeanDefinitionProducer producer : producers) {
            BeanDefinitionReference<?> reference = producer.reference;
            if (reference != null) {
                index.computeIfAbsent(reference.getBeanDefinitionName(), name -> new ArrayList<>(1)).add(producer);
            }
        }
    }

    @Override
    public <B> Iterable<BeanDefinition<B>> getBeanDefinitions(BeanResolutionContext beanResolutionContext,
                                                              Argument<B> beanType,
                                                              @Nullable Predicate<BeanDefinitionReference<B>> refPredicate,
                                                              @Nullable Predicate<BeanDefinition<B>> defPredicate) {
        return getBeanDefinitions(resolveProducersForBeanType(beanType), null, beanResolutionContext, beanType, refPredicate, defPredicate);
    }

    private <B> Iterable<BeanDefinition<B>> getBeanDefinitions(Collection<BeanDefinitionProducer> producers,
                                                               BeanContext beanContext,
                                                               Argument<B> beanType,
                                                               @Nullable Predicate<BeanDefinitionReference<B>> refPredicate,
                                                               @Nullable Predicate<BeanDefinition<B>> defPredicate) {
        return getBeanDefinitions(producers, beanContext, null, beanType, refPredicate, defPredicate);
    }

    private <B> Iterable<BeanDefinition<B>> getBeanDefinitions(Collection<BeanDefinitionProducer> producers,
                                                               @Nullable
                                                               BeanContext beanContext,
                                                               @Nullable
                                                               BeanResolutionContext beanResolutionContext,
                                                               Argument<B> beanType,
                                                               @Nullable Predicate<BeanDefinitionReference<B>> refPredicate,
                                                               @Nullable Predicate<BeanDefinition<B>> defPredicate) {
        return new Iterable<>() {

            @Override
            public Iterator<BeanDefinition<B>> iterator() {
                Iterator<BeanDefinitionProducer> iterator = producers.iterator();
                return new Iterator<>() {

                    @Nullable
                    private BeanDefinition<B> next;

                    private void advance() {
                        while (next == null && iterator.hasNext()) {
                            next = iterator.next().getDefinitionIfEnabled(
                                beanResolutionContext != null ? beanResolutionContext.getContext() : Objects.requireNonNull(beanContext, "Bean context is required"),
                                beanResolutionContext,
                                beanResolutionCustomizer,
                                beanType,
                                refPredicate,
                                defPredicate
                            );
                        }
                    }

                    @Override
                    public boolean hasNext() {
                        advance();
                        return next != null;
                    }

                    @Override
                    public BeanDefinition<B> next() {
                        advance();
                        if (next == null) {
                            throw new NoSuchElementException();
                        }
                        BeanDefinition<B> value = next;
                        next = null;
                        return value;
                    }
                };
            }
        };
    }

    @Override
    public Iterable<BeanDefinitionReference<Object>> getBeanReferences(BeanContext beanContext) {
        return new Iterable<>() {

            @Override
            public Iterator<BeanDefinitionReference<Object>> iterator() {
                Iterator<BeanDefinitionProducer> iterator = requireBeans().all.iterator();
                return new Iterator<>() {

                    @Nullable
                    private BeanDefinitionReference<Object> next;

                    private void advance() {
                        while (next == null && iterator.hasNext()) {
                            next = iterator.next().getReferenceIfEnabled(beanContext);
                        }
                    }

                    @Override
                    public boolean hasNext() {
                        advance();
                        return next != null;
                    }

                    @Override
                    public BeanDefinitionReference<Object> next() {
                        advance();
                        if (next == null) {
                            throw new NoSuchElementException();
                        }
                        BeanDefinitionReference<Object> value = next;
                        next = null;
                        return value;
                    }
                };
            }
        };
    }

    private List<BeanDefinitionProducer> resolveProducersForBeanType(Argument<?> beanType) {
        Class<?> type = beanType.getType();
        Beans beansNotNull = requireBeans();
        if (type == Object.class) {
            return beansNotNull.all;
        }
        List<BeanDefinitionProducer> producers = beansNotNull.beanIndex.get(type);
        if (producers == null) {
            return List.of();
        }
        return producers;
    }

    /**
     * The loaded definitions, which a {@link #reset()} drops when the context stops: a lookup that races the
     * stop, such as a request still in flight, gets the same lifecycle error as a bean lookup, not a null pointer.
     */
    private Beans requireBeans() {
        Beans current = beans;
        if (current == null) {
            throw new IllegalStateException("Cannot resolve bean definitions until the context is running");
        }
        return current;
    }

    @Override
    public void reset() {
        beans = null;
        // the lookup caches hold the definitions of the beans dropped above, and so the beans they supply;
        // under the lock, a lookup that read those beans before cannot publish a cache of them after
        synchronized (lookupCachesLock) {
            producersByDefinitionName = null;
            replacingProducers = null;
        }
        synchronized (disabledBeans) {
            disabledBeans.clear();
        }
        additionalBeanDefinitions.clear();
        additionalBeanConfigurations.clear();
    }

    /**
     * The definition to remove.
     *
     * @param definition The definition to remove
     */
    @Internal
    @Override
    public void removeBeanDefinition(RuntimeBeanDefinition<?> definition) {
        Class<?> beanType = definition.getBeanType();
        Beans loaded = requireBeans();
        for (Class<?> indexedType : loaded.beanIndex.keySet()) {
            if (indexedType == beanType || indexedType.isAssignableFrom(beanType)) {
                resolveTypeIndex(indexedType).forEach(p -> p.disableIfMatch(definition));
                break;
            }
        }
        loaded.all.forEach(p -> p.disableIfMatch(definition));
    }

    @Override
    public void trackDisabled(QualifiedBeanType<?> beanType, List<String> reasons) {
        try {
            @SuppressWarnings("unchecked")
            Argument<Object> argument = (Argument<Object>) beanType.getGenericBeanType();
            @SuppressWarnings("unchecked")
            Qualifier<Object> declaredQualifier = (Qualifier<Object>) beanType.getDeclaredQualifier();
            DisabledBean<Object> disabledBean = new DisabledBean<>(
                argument,
                declaredQualifier,
                reasons
            );
            synchronized (disabledBeans) {
                disabledBeans.add(disabledBean);
            }
        } catch (Exception | NoClassDefFoundError e) {
            // it is theoretically possible that resolving the generic type results in an error
            // in this case just ignore this as the maps built here are purely to aid error diagnosis
        }
    }

    @Override
    public Iterable<BeanDefinition<Object>> getEagerInitBeans(BeanContext beanContext) {
        return getBeanDefinitions(requireBeans().eagerInitBeans, beanContext, Argument.OBJECT_ARGUMENT, null, null);
    }

    @Override
    public Iterable<BeanDefinition<Object>> getProcessedBeans(BeanContext beanContext) {
        return getBeanDefinitions(requireBeans().processedBeans, beanContext, Argument.OBJECT_ARGUMENT, null, null);
    }

    @Override
    public Iterable<BeanDefinition<Object>> getParallelBeans(BeanContext beanContext) {
        return getBeanDefinitions(requireBeans().parallelBeans, beanContext, Argument.OBJECT_ARGUMENT, null, null);
    }

    @Override
    public Iterable<BeanDefinition<Object>> getTargetProxyBeans(BeanContext beanContext) {
        return getBeanDefinitions(requireBeans().proxyTargetBeans, beanContext, Argument.OBJECT_ARGUMENT, null, null);
    }

    @Override
    public Iterable<BeanDefinition<Object>> getReplacingBeans(BeanContext beanContext) {
        Beans current = beans;
        if (current == null) {
            return List.of();
        }
        List<BeanDefinitionProducer> producers = replacingProducers(current);
        if (producers.isEmpty()) {
            return List.of();
        }
        return getBeanDefinitions(producers, beanContext, Argument.OBJECT_ARGUMENT, null, null);
    }

    private List<BeanDefinitionProducer> replacingProducers(Beans current) {
        // read before the producers are, so that one added meanwhile has the next lookup find them again
        int count = current.all.size();
        ReplacingProducers cached = replacingProducers;
        if (cached != null && cached.beans == current && cached.count == count) {
            return cached.producers;
        }
        List<BeanDefinitionProducer> producers = new ArrayList<>(2);
        for (BeanDefinitionProducer producer : current.all) {
            BeanDefinitionReference<?> reference = producer.reference;
            if (reference != null && reference.hasAnnotation(Replaces.class)) {
                producers.add(producer);
            }
        }
        synchronized (lookupCachesLock) {
            // not after a reset dropped the beans read, see reset
            if (beans == current) {
                replacingProducers = new ReplacingProducers(current, count, producers);
            }
        }
        return producers;
    }

    @Override
    public List<DisabledBean<?>> getDisabledBeans(BeanContext beanContext) {
        synchronized (disabledBeans) {
            return new ArrayList<>(disabledBeans);
        }
    }

    private Collection<BeanDefinitionProducer> resolveTypeIndex(Class<?> indexedType) {
        return resolveTypeIndex(requireBeans(), indexedType);
    }

    private static Collection<BeanDefinitionProducer> resolveTypeIndex(Beans beans, Class<?> indexedType) {
        return beans.beanIndex.computeIfAbsent(indexedType, COMPUTE_PUBLISHED_INDEXES_FN);
    }

    @Override
    public boolean exists(Class<?> beanType) {
        if (beans == null) {
            for (BeanDefinitionReference<?> beanDefinitionReference : resolveBeanDefinitionReferences()) {
                if (beanType.isAssignableFrom(beanDefinitionReference.getBeanType())) {
                    return true;
                }
            }
            return false;
        }
        List<BeanDefinitionProducer> refs = beans.beanIndex.get(beanType);
        return refs != null && !refs.isEmpty();
    }

    private void readBeanDefinitionReferences(BeanContext beanContext) {
        if (beans == null) {
            beans = createBeans(resolveBeanDefinitionReferences(), additionalBeanConfigurations);
            additionalBeanConfigurations.clear();
        }
        if (!additionalBeanDefinitions.isEmpty()) {
            for (BeanDefinitionProducer additionalBeanDefinition : additionalBeanDefinitions) {
                BeanDefinitionReference<?> reference = additionalBeanDefinition.reference;
                if (reference == null) {
                    continue;
                }
                addBeanDefinition(additionalBeanDefinition);
                for (Map.Entry<BeanConfiguration, List<BeanDefinitionProducer>> e : beans.byConfiguration) {
                    BeanConfiguration configuration = e.getKey();
                    if (!configuration.isEnabled(beanContext) && configuration.isWithin(reference)) {
                        additionalBeanDefinition.disable();
                    }
                }
                for (BeanConfiguration additionalBeanConfiguration : additionalBeanConfigurations) {
                    if (!additionalBeanConfiguration.isEnabled(beanContext) && additionalBeanConfiguration.isWithin(reference)) {
                        additionalBeanDefinition.disable();
                    }
                }
            }
        }

        if (!beans.byConfiguration.isEmpty()) {
            for (Map.Entry<BeanConfiguration, List<BeanDefinitionProducer>> e : beans.byConfiguration) {
                List<BeanDefinitionProducer> producers = e.getValue();
                BeanConfiguration configuration = e.getKey();
                if (!producers.isEmpty() && !configuration.isEnabled(beanContext)) {
                    for (BeanDefinitionProducer producer : producers) {
                        producer.disable();
                    }
                }
            }
        }
        for (BeanConfiguration additionalBeanConfiguration : additionalBeanConfigurations) {
            if (!additionalBeanConfiguration.isEnabled(beanContext)) {
                for (BeanDefinitionProducer producer : beans.all) {
                    BeanDefinitionReference<?> reference = producer.reference;
                    if (reference != null && additionalBeanConfiguration.isWithin(reference)) {
                        producer.disable();
                    }
                }
            }
        }
        if (eagerInitSingletons || eagerInitStereotypesPresent) {
            for (BeanDefinitionProducer beanDefinitionProducer : beans.all) {
                BeanDefinitionReference<?> reference = beanDefinitionProducer.reference;
                if (reference != null && isEagerInit(reference)) {
                    beans.eagerInitBeans.add(beanDefinitionProducer);
                }
            }
        }
    }


    private boolean isEagerInit(BeanDefinitionReference<?> beanDefinitionReference) {
        return eagerInitSingletons && beanDefinitionReference.isSingleton() ||
            eagerInitStereotypesPresent && beanDefinitionReference.getAnnotationMetadata().hasDeclaredStereotype(eagerInitStereotypes);
    }

    private static Beans createBeans(List<BeanDefinitionReference<?>> beanDefinitionReferences, List<BeanConfiguration> beanConfigurations) {
        List<BeanDefinitionProducer> eagerInitBeans = new ArrayList<>(20);
        List<BeanDefinitionProducer> processedBeans = new ArrayList<>(10);
        List<BeanDefinitionProducer> parallelBeans = new ArrayList<>(10);

        Map<Class<?>, List<BeanDefinitionProducer>> indexByType = CollectionUtils.newHashMap(beanDefinitionReferences.size());
        List<BeanDefinitionProducer> all = new ArrayList<>(beanDefinitionReferences.size());
        List<BeanDefinitionProducer> proxyTargetBeans = new ArrayList<>(beanDefinitionReferences.size());
        for (BeanDefinitionReference<?> beanDefinitionReference : beanDefinitionReferences) {
            all.add(new BeanDefinitionProducer(beanDefinitionReference));
        }

        List<Map.Entry<BeanConfiguration, List<BeanDefinitionProducer>>> byConfiguration = new ArrayList<>(beanConfigurations.size());
        for (BeanConfiguration beanConfiguration : beanConfigurations) {
            byConfiguration.add(Map.entry(beanConfiguration, new ArrayList<>()));
        }

        for (BeanDefinitionProducer beanDefinitionProducer : all) {
            BeanDefinitionReference<?> beanDefinitionReference = beanDefinitionProducer.reference;
            if (beanDefinitionReference == null) {
                continue;
            }
            for (Map.Entry<BeanConfiguration, List<BeanDefinitionProducer>> e : byConfiguration) {
                BeanConfiguration configuration = e.getKey();
                if (configuration.isWithin(beanDefinitionReference)) {
                    e.getValue().add(beanDefinitionProducer);
                }
            }
            if (beanDefinitionReference.isProxiedBean()) {
                beanDefinitionProducer.disable();
                indexDisabledBean(indexByType, beanDefinitionReference);
                // retain only if proxy target otherwise the target is never used
                if (beanDefinitionReference.isProxyTarget()) {
                    proxyTargetBeans.add(new BeanDefinitionProducer(beanDefinitionReference));
                }
                continue;
            }

            if (beanDefinitionReference.isContextScope()) {
                eagerInitBeans.add(beanDefinitionProducer);
            } else if (beanDefinitionReference.isParallel()) {
                parallelBeans.add(beanDefinitionProducer);
            }
            if (beanDefinitionReference.requiresMethodProcessing()) {
                processedBeans.add(beanDefinitionProducer);
            }

            indexBean(indexByType, beanDefinitionProducer);
        }

        ConcurrentHashMap<Class<?>, List<BeanDefinitionProducer>> publishedIndex = new ConcurrentHashMap<>(indexByType.size());
        for (Map.Entry<Class<?>, List<BeanDefinitionProducer>> indexed : indexByType.entrySet()) {
            publishedIndex.put(indexed.getKey(), new CopyOnWriteArrayList<>(indexed.getValue()));
        }

        return new Beans(
            eagerInitBeans,
            processedBeans,
            parallelBeans,
            new CopyOnWriteArrayList<>(all),
            proxyTargetBeans,
            publishedIndex,
            byConfiguration
        );
    }

    private static void indexBean(Map<Class<?>, List<BeanDefinitionProducer>> indexByType, BeanDefinitionProducer beanDefinitionProducer) {
        BeanDefinitionReference<?> reference = beanDefinitionProducer.reference;
        if (reference == null) {
            return;
        }
        Set<Class<?>> exposedTypes = reference.getExposedTypes();
        if (exposedTypes.isEmpty()) {
            // The reference must be compiled prior to v5, use reflection to find exposed types till it's recompiled
            exposedTypes = ReflectionUtils.getAllClassesInHierarchy(reference.getBeanType());
        }
        for (Class<?> indexedType : exposedTypes) {
            indexByType.computeIfAbsent(indexedType, COMPUTE_INDEXES_FN).add(beanDefinitionProducer);
        }
        // A bean can also be enumerated by the types it is @Indexed by, even ones it does not implement
        for (Class<?> indexedType : reference.getIndexes()) {
            if (!exposedTypes.contains(indexedType)) {
                indexByType.computeIfAbsent(indexedType, COMPUTE_INDEXES_FN).add(beanDefinitionProducer);
            }
        }
    }

    private static void indexDisabledBean(Map<Class<?>, List<BeanDefinitionProducer>> indexByType, BeanDefinitionReference<?> reference) {
        // For disabled beans we want to initialize the index collection, otherwise MISS will cause N search
        for (Class<?> indexedType : reference.getExposedTypes()) {
            indexByType.computeIfAbsent(indexedType, COMPUTE_INDEXES_FN);
        }
        for (Class<?> indexedType : reference.getIndexes()) {
            indexByType.computeIfAbsent(indexedType, COMPUTE_INDEXES_FN);
        }
    }

    private List<BeanDefinitionReference<?>> resolveBeanDefinitionReferences() {
        List<BeanDefinitionReference<?>> refs = beanDefinitionReferencesProvider.provide(classLoader);
        if (beansPredicate != null) {
            List<BeanDefinitionReference<?>> list = new ArrayList<>(refs.size());
            for (BeanDefinitionReference<?> ref : refs) {
                if (beansPredicate.test(ref)) {
                    list.add(ref);
                }
            }
            refs = list;
        }
        return refs;
    }

    private record ProducersByDefinitionName(Beans beans, Map<String, List<BeanDefinitionProducer>> index) {
    }

    private record ReplacingProducers(Beans beans, int count, List<BeanDefinitionProducer> producers) {
    }

    private record Beans(
        List<BeanDefinitionProducer> eagerInitBeans,
        List<BeanDefinitionProducer> processedBeans,
        List<BeanDefinitionProducer> parallelBeans,
        List<BeanDefinitionProducer> all,
        List<BeanDefinitionProducer> proxyTargetBeans,
        ConcurrentHashMap<Class<?>, List<BeanDefinitionProducer>> beanIndex,
        List<Map.Entry<BeanConfiguration, List<BeanDefinitionProducer>>> byConfiguration
    ) {
    }

    /**
     * The class adds the caching of the enabled decision + the definition instance.
     * NOTE: The class can be accessed in multiple threads, we do allow for the fields to be possibly initialized concurrently - multiple times.
     *
     * @since 4.0.0
     */
    @Internal
    private static final class BeanDefinitionProducer {
        private static final AtomicReferenceFieldUpdater<BeanDefinitionProducer, Object> DEFINITION_UPDATER =
            AtomicReferenceFieldUpdater.newUpdater(BeanDefinitionProducer.class, Object.class, "definition");
        private static final Object DEFINITION_DISABLED_SENTINEL = "";

        /**
         * Initially the reference, may be set to {@code null} by {@link #disable()} or if
         * {@link #getReferenceIfEnabled} determines the ref is disabled.
         */
        @Nullable
        @SuppressWarnings("java:S3077")
        private volatile BeanDefinitionReference<?> reference;
        /**
         * Initially {@code null}. If the {@link #reference} is enabled, and the definition from it
         * is also enabled, this is set to the {@link BeanDefinition}. If the definition is
         * disabled (either through conditions or explicitly by {@link #disable()}), this is set to
         * {@link #DEFINITION_DISABLED_SENTINEL}.
         */
        @Nullable
        @SuppressWarnings("java:S3077")
        private volatile Object definition;

        BeanDefinitionProducer(BeanDefinitionReference<?> reference) {
            this.reference = reference;
        }

        private static boolean isReferenceEnabled(@Nullable BeanDefinitionReference<?> ref, BeanContext context, @Nullable BeanResolutionContext resolutionContext) {
            if (ref == null) {
                return false;
            }
            if (ref instanceof io.micronaut.context.AbstractInitializableBeanDefinitionAndReference<?> referenceAndDefinition) {
                return referenceAndDefinition.isEnabled(context, resolutionContext, true);
            }
            return ref.isEnabled(context);
        }

        static boolean isDefinitionEnabled(BeanContext context,
                                           @Nullable BeanResolutionContext resolutionContext,
                                           @Nullable BeanDefinition<?> def) {
            if (def == null) {
                return false;
            }
            if (def instanceof io.micronaut.context.AbstractInitializableBeanDefinitionAndReference<?> definitionAndReference) {
                return definitionAndReference.isEnabled(context, resolutionContext, false);
            }
            return def.isEnabled(context, resolutionContext);
        }

        @Nullable
        <T> BeanDefinitionReference<T> getReferenceIfEnabled(BeanContext context) {
            return getReferenceIfEnabled(context, null);
        }

        @Nullable
        <T> BeanDefinitionReference<T> getReferenceIfEnabled(BeanContext context, @Nullable BeanResolutionContext resolutionContext) {
            BeanDefinitionReference ref = reference;
            if (ref == null) {
                return null;
            }
            if (isReferenceEnabled(ref, context, resolutionContext)) {
                return ref;
            } else {
                // Only permanently disable if the context is running.
                // Before startup, property sources may not yet be processed
                // into the environment resolver, so condition evaluation
                // results are unreliable and should not be cached.
                if (context.isRunning()) {
                    this.reference = null;
                }
                return null;
            }
        }

        @Nullable
        <T> BeanDefinition<T> getDefinitionIfEnabled(BeanContext context,
                                                     @Nullable BeanResolutionContext resolutionContext,
                                                     BeanResolutionCustomizer beanResolutionCustomizer,
                                                     @Nullable Argument<T> beanType,
                                                     @Nullable Predicate<BeanDefinitionReference<T>> refPredicate,
                                                     @Nullable Predicate<BeanDefinition<T>> defPredicate) {
            Object defObject = this.definition;
            if (defObject == DEFINITION_DISABLED_SENTINEL) {
                // Disabled for good, nothing replaces the sentinel: evaluating the conditions again could not
                // enable the definition, and would track it as disabled once more on every lookup
                return null;
            }
            if (defObject != null) {
                if (refPredicate != null) {
                    BeanDefinitionReference<T> ref = (BeanDefinitionReference<T>) reference;
                    if (ref == null || !refPredicate.test(ref)) {
                        return null;
                    }
                }
                BeanDefinition<T> def = (BeanDefinition<T>) defObject;
                if (beanType != null && !(beanType.getType().equals(Object.class) || beanResolutionCustomizer.isCandidateBean(beanType, def) || isIndexedBy(beanType))) {
                    return null;
                }
                if (defPredicate != null && !defPredicate.test(def)) {
                    return null;
                }
                return def;
            }
            BeanDefinitionReference<T> ref = getReferenceIfEnabled(context, resolutionContext);
            if (ref == null) {
                if (context.isRunning()) {
                    // shortcut for future calls
                    this.definition = DEFINITION_DISABLED_SENTINEL;
                }
                return null;
            }
            if (beanType != null && !(beanType.getType().equals(Object.class) || beanResolutionCustomizer.isCandidateBean(beanType, ref) || isIndexedBy(beanType))) {
                return null;
            }
            if (refPredicate != null && !refPredicate.test(ref)) {
                return null;
            }
            BeanDefinition<T> def = ref.load(context);
            if (def == null) {
                return null;
            }
            if (defPredicate != null && !defPredicate.test(def)) {
                return null;
            }
            if (isDefinitionEnabled(context, resolutionContext, def)) {
                if (DEFINITION_UPDATER.compareAndSet(this, null, def)) {
                    return def;
                } else {
                    defObject = this.definition;
                    return defObject != DEFINITION_DISABLED_SENTINEL && defObject != null ? (BeanDefinition<T>) defObject : null;
                }
            } else {
                this.definition = DEFINITION_DISABLED_SENTINEL;
                return null;
            }
        }

        /**
         * Whether the bean is explicitly indexed by the requested type. A bean annotated with
         * {@code @Indexed(Marker.class)} is enumerable by {@code Marker} even when it does not implement it.
         * A bean that implements the type but does not expose it (for example {@code @Bean(typed = ...)})
         * is deliberately hidden from that type and is not enumerable by it.
         *
         * @param beanType The requested bean type
         * @return True if the bean declares an index for exactly the requested type and does not implement it
         */
        private boolean isIndexedBy(Argument<?> beanType) {
            BeanDefinitionReference<?> ref = reference;
            if (ref == null) {
                return false;
            }
            Class<?> type = beanType.getType();
            for (Class<?> indexedType : ref.getIndexes()) {
                if (indexedType == type) {
                    return !type.isAssignableFrom(ref.getBeanType());
                }
            }
            return false;
        }

        void disableIfMatch(BeanDefinitionReference<?> toDisable) {
            if (Objects.equals(toDisable, this.reference)) {
                disable();
            }
        }

        void disable() {
            this.reference = null;
            this.definition = DEFINITION_DISABLED_SENTINEL;
        }

        @Override
        public String toString() {
            Object def = definition;
            if (def != null) {
                return def.toString();
            }
            BeanDefinitionReference ref = reference;
            if (ref == null) {
                return "BeanDefinitionProducer{disabled}";
            }
            return ref.toString();
        }
    }
}

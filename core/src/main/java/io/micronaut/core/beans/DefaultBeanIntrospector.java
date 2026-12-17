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
package io.micronaut.core.beans;

import io.micronaut.core.beans.exceptions.IntrospectionException;
import io.micronaut.core.io.service.SoftServiceLoader;
import io.micronaut.core.order.OrderUtil;
import io.micronaut.core.reflect.ClassUtils;
import io.micronaut.core.util.ArgumentUtils;
import io.micronaut.core.util.CollectionUtils;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;

import java.lang.ref.SoftReference;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * Default implementation of the {@link BeanIntrospector} interface that uses service loader to discovery introspections.
 *
 * @author graemerocher
 * @since 1.1
 * @see BeanIntrospector
 * @see BeanIntrospection
 */
class DefaultBeanIntrospector implements ReloadableBeanIntrospector {

    private static final Logger LOG = ClassUtils.getLogger(DefaultBeanIntrospector.class);
    private static final String MICRONAUT_INTROSPECTIONS_USE_CONTEXT_CLASSLOADER = "micronaut.introspections.use.context.classloader";

    @Nullable
    @SuppressWarnings("java:S3077") // resolveIntrospections returns an unmodifiable map, published once under double checked locking
    private volatile Map<String, BeanIntrospectionReference<Object>> introspectionMap;
    @Nullable
    @SuppressWarnings("java:S3077") // ResolvedIntrospections pairs an introspectionMap reference with its concurrent byType cache
    private volatile ResolvedIntrospections introspectionCache;
    @Nullable
    @SuppressWarnings("java:S3077") // resolveFallbacks returns an immutable List.copyOf, published once under double checked locking
    private volatile List<BeanIntrospectionFallback> fallbacks;
    private final ClassLoader classLoader;
    private final boolean useContextClassLoader;
    /**
     * The indexes of loaders other than this introspector's own. The values are held softly because a
     * generated reference strongly refers to the loader that is the key, so a strongly held value would
     * keep a retired loader alive; a softly held one is collected under memory pressure and the loader with it.
     *
     * <p>Until then a loader that is no longer used stays: a development launcher, the only caller of
     * {@link #invalidate(ClassLoader)}, invalidates every generation it retires, which removes its entries at once.
     * Outside development mode the loaders a lookup goes through, the thread context loader and the loaders of
     * bean types, stay in use and keep their index for as long as they live.</p>
     */
    private final Map<ClassLoader, SoftReference<ResolvedIntrospections>> otherIntrospections = Collections.synchronizedMap(new WeakHashMap<>());
    private final Map<ClassLoader, SoftReference<List<BeanIntrospectionFallback>>> otherFallbacks = Collections.synchronizedMap(new WeakHashMap<>());
    /**
     * Counts the invalidations, written under {@code this}, so a resolution that overlapped one is not kept.
     */
    private volatile long invalidations;
    /**
     * The view of this introspector without its fallbacks; it holds no state of its own.
     */
    private final BeanIntrospector generatedOnly = new GeneratedOnly();

    /**
     * Creates an introspector that uses this class' class loader and may follow the context class loader setting.
     */
    DefaultBeanIntrospector() {
        this(DefaultBeanIntrospector.class.getClassLoader(), true);
    }

    /**
     * Creates an introspector bound to the supplied class loader.
     *
     * @param classLoader The class loader to load introspections
     */
    DefaultBeanIntrospector(ClassLoader classLoader) {
        this(classLoader, false);
    }

    /**
     * Creates an introspector bound to the supplied class loader.
     *
     * @param classLoader The class loader to load introspections
     * @param useContextClassLoader Whether to allow the context class loader setting to override the supplied class loader
     */
    private DefaultBeanIntrospector(ClassLoader classLoader, boolean useContextClassLoader) {
        this.classLoader = classLoader;
        this.useContextClassLoader = useContextClassLoader;
    }

    @Override
    public Collection<BeanIntrospection<Object>> findIntrospections(Predicate<? super BeanIntrospectionReference<?>> filter) {
        ArgumentUtils.requireNonNull("filter", filter);
        Collection<BeanIntrospectionReference<Object>> references = getIntrospections().values();
        List<BeanIntrospection<Object>> result = new ArrayList<>();
        for (BeanIntrospectionReference<Object> reference : references) {
            if (filter.test(reference)) {
                result.add(reference.load());
            }
        }
        return result;
    }

    @Override
    public Collection<Class<?>> findIntrospectedTypes(Predicate<? super BeanIntrospectionReference<?>> filter) {
        ArgumentUtils.requireNonNull("filter", filter);
        Collection<BeanIntrospectionReference<Object>> references = getIntrospections().values();
        Set<Class<?>> result = new LinkedHashSet<>();
        for (BeanIntrospectionReference<Object> reference : references) {
            if (filter.test(reference)) {
                result.add(reference.getBeanType());
            }
        }
        return result;
    }

    @Override
    public Optional<Class<?>> findIntrospectedType(String name) {
        ArgumentUtils.requireNonNull("name", name);
        BeanIntrospectionReference<Object> reference = getIntrospections().get(name);
        if (reference == null || !reference.isPresent()) {
            return Optional.empty();
        }
        return Optional.of(reference.getBeanType());
    }

    @Override
    @SuppressWarnings("java:S1181")
    public <T> Optional<BeanIntrospection<T>> findIntrospection(Class<T> beanType) {
        return findIntrospection(beanType, true);
    }

    @Override
    public BeanIntrospector withoutFallbacks() {
        return generatedOnly;
    }

    @SuppressWarnings("java:S1181")
    private <T> Optional<BeanIntrospection<T>> findIntrospection(Class<T> beanType, boolean useFallbacks) {
        ArgumentUtils.requireNonNull("beanType", beanType);
        ClassLoader effectiveClassLoader = resolveClassLoader();
        @SuppressWarnings("unchecked") final BeanIntrospectionReference<T> reference =
                (BeanIntrospectionReference<T>) findIntrospectionReference(beanType, effectiveClassLoader);
        try {
            if (reference != null) {
                if (LOG.isDebugEnabled()) {
                    LOG.debug("Found BeanIntrospection for type: {},", reference.getBeanType());
                }
                return Optional.of(reference.load());
            }
        } catch (Throwable e) {
            throw new IntrospectionException("Error loading BeanIntrospection for type [" + beanType + "]: " + e.getMessage(), e);
        }
        if (!useFallbacks) {
            return Optional.empty();
        }
        // a fallback describes a class it was never compiled against, so asking it can fail on a type it does
        // not serve - reading a member whose type is an absent optional dependency throws NoClassDefFoundError -
        // and a failure of one fallback must stay a lookup miss, which is what the callers of a find expect.
        // An error of the virtual machine is not such a failure and is left to propagate
        for (BeanIntrospectionFallback fallback : getFallbacks(effectiveClassLoader)) {
            try {
                Optional<BeanIntrospection<T>> fallbackIntrospection = fallback.findIntrospection(beanType);
                if (fallbackIntrospection.isPresent()) {
                    if (LOG.isDebugEnabled()) {
                        LOG.debug("Found BeanIntrospection for type {} from fallback {}", beanType, fallback);
                    }
                    return fallbackIntrospection;
                }
            } catch (Exception | LinkageError e) {
                if (LOG.isDebugEnabled()) {
                    LOG.debug("Fallback {} failed to supply a BeanIntrospection for type {}, continuing", fallback, beanType, e);
                }
            }
        }
        if (LOG.isDebugEnabled()) {
            LOG.debug("No BeanIntrospection found for bean type: {}", beanType);
        }
        return Optional.empty();
    }

    /**
     * The introspection reference of the class loader the introspections are resolved with, or else of the class loader
     * of the bean type, which may be a child class loader that the introspector cannot see.
     * The class loader of the bean type is only asked when it shares this class' {@link BeanIntrospectionReference}:
     * one that loads Micronaut on its own, as the application class loader does under a test harness that runs Micronaut
     * in a class loader of its own, has introspections that cannot be cast to it, and a type from there is a lookup miss.
     */
    @Nullable
    private BeanIntrospectionReference<Object> findIntrospectionReference(Class<?> beanType, ClassLoader effectiveClassLoader) {
        ResolvedIntrospections resolved = getResolvedIntrospections(effectiveClassLoader);
        BeanIntrospectionReference<Object> reference = resolved.byType().get(beanType);
        if (reference != null) {
            return reference;
        }
        String beanTypeName = beanType.getName();
        reference = resolved.byName().get(beanTypeName);
        if (reference != null && reference.getBeanType() == beanType) {
            resolved.byType().putIfAbsent(beanType, reference);
            return reference;
        }
        // missing, or the introspection of another class loader's class of the same name, as when each deployment
        // defines its own copy of the class: the class loader of the bean type is the one that knows its introspection
        ClassLoader beanClassLoader = beanType.getClassLoader();
        if (beanClassLoader != null && beanClassLoader != effectiveClassLoader && sharesBeanIntrospectionReference(beanClassLoader)) {
            ResolvedIntrospections beanResolved = getResolvedIntrospections(beanClassLoader);
            reference = beanResolved.byType().get(beanType);
            if (reference != null) {
                return reference;
            }
            reference = beanResolved.byName().get(beanTypeName);
            if (reference != null && reference.getBeanType() == beanType) {
                beanResolved.byType().putIfAbsent(beanType, reference);
                return reference;
            }
        }
        return null;
    }

    private Map<String, BeanIntrospectionReference<Object>> getIntrospections() {
        return getIntrospections(resolveClassLoader());
    }

    private Map<String, BeanIntrospectionReference<Object>> getIntrospections(ClassLoader effectiveClassLoader) {
        return getResolvedIntrospections(effectiveClassLoader).byName();
    }

    @Override
    public void invalidate(ClassLoader changed) {
        ArgumentUtils.requireNonNull("changed", changed);
        synchronized (this) {
            if (sees(classLoader, changed)) {
                introspectionMap = null;
                introspectionCache = null;
                fallbacks = null;
            } else if (holdsClassesItsLoaderDoesNotSee(classLoader, introspectionMap)) {
                introspectionMap = null;
                introspectionCache = null;
            }
            otherIntrospections.entrySet().removeIf(entry -> {
                ResolvedIntrospections resolved = entry.getValue().get();
                return sees(entry.getKey(), changed)
                    || holdsClassesItsLoaderDoesNotSee(entry.getKey(), resolved != null ? resolved.byName() : null);
            });
            removeSeeing(otherFallbacks, changed);
            invalidations++;
        }
    }

    /**
     * Whether an index holds a reference of a class its loader does not see: a provider may also list what the context
     * class loader of the thread that resolved the index sees, and such a thread may have been running a generation
     * the launcher has since retired.
     */
    private static boolean holdsClassesItsLoaderDoesNotSee(@Nullable ClassLoader loader, @Nullable Map<String, BeanIntrospectionReference<Object>> index) {
        if (index != null) {
            for (BeanIntrospectionReference<Object> reference : index.values()) {
                ClassLoader defining = reference.getClass().getClassLoader();
                if (defining != null && !sees(loader, defining)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Removes the entries of the loaders that see a changed one from a cache made with
     * {@link Collections#synchronizedMap(Map)}, whose key set runs {@code removeIf} under the map's own lock.
     */
    private static void removeSeeing(Map<ClassLoader, ?> cache, ClassLoader changed) {
        cache.keySet().removeIf(loader -> sees(loader, changed));
    }

    /**
     * Whether a loader sees the classes of another: it is that loader, or delegates to it as one of its parents.
     */
    private static boolean sees(@Nullable ClassLoader loader, ClassLoader changed) {
        for (ClassLoader current = loader; current != null; current = current.getParent()) {
            if (current == changed) {
                return true;
            }
        }
        return false;
    }

    private ResolvedIntrospections getResolvedIntrospections(ClassLoader effectiveClassLoader) {
        if (effectiveClassLoader != classLoader) {
            // the index of another loader (the thread context loader, or the loader of a bean type) is kept
            // per loader rather than scanned on every lookup
            return cached(otherIntrospections, effectiveClassLoader, this::resolveOtherIntrospections);
        }
        Map<String, BeanIntrospectionReference<Object>> resolvedIntrospectionMap = this.introspectionMap;
        if (resolvedIntrospectionMap == null) {
            synchronized (this) { // double check
                resolvedIntrospectionMap = this.introspectionMap;
                if (resolvedIntrospectionMap == null) {
                    resolvedIntrospectionMap = resolveIntrospections(classLoader);
                    this.introspectionMap = resolvedIntrospectionMap;
                    this.introspectionCache = new ResolvedIntrospections(resolvedIntrospectionMap, new ConcurrentHashMap<>());
                }
            }
        }
        ResolvedIntrospections cache = this.introspectionCache;
        if (cache == null || cache.byName() != resolvedIntrospectionMap) {
            synchronized (this) {
                cache = this.introspectionCache;
                if (this.introspectionMap == resolvedIntrospectionMap && (cache == null || cache.byName() != resolvedIntrospectionMap)) {
                    cache = new ResolvedIntrospections(resolvedIntrospectionMap, new ConcurrentHashMap<>());
                    this.introspectionCache = cache;
                } else if (cache == null || cache.byName() != resolvedIntrospectionMap) {
                    // invalidated concurrently: return a one-off view without publishing the retired map
                    return new ResolvedIntrospections(resolvedIntrospectionMap, new ConcurrentHashMap<>());
                }
            }
        }
        return cache;
    }

    /**
     * The fallbacks registered as services, in order, resolved with the same class loader the introspections
     * are resolved with so that a fallback and a generated introspection are never looked for in two places.
     * Only the fallbacks of the class loader of this introspector are cached, as {@link #getIntrospections()}
     * caches only that class loader's introspections.
     */
    private List<BeanIntrospectionFallback> getFallbacks(ClassLoader effectiveClassLoader) {
        if (effectiveClassLoader != classLoader) {
            return cached(otherFallbacks, effectiveClassLoader, this::resolveFallbacks);
        }
        List<BeanIntrospectionFallback> resolvedFallbacks = this.fallbacks;
        if (resolvedFallbacks == null) {
            synchronized (this) { // double check
                resolvedFallbacks = this.fallbacks;
                if (resolvedFallbacks == null) {
                    resolvedFallbacks = resolveFallbacks(classLoader);
                    this.fallbacks = resolvedFallbacks;
                }
            }
        }
        return resolvedFallbacks;
    }

    private <V> V cached(Map<ClassLoader, SoftReference<V>> cache, ClassLoader loader, Function<ClassLoader, V> resolver) {
        SoftReference<V> reference = cache.get(loader);
        V value = reference != null ? reference.get() : null;
        if (value == null) {
            long invalidationsBefore = invalidations;
            value = resolver.apply(loader);
            synchronized (this) {
                // a resolution that overlapped an invalidation saw the classes before the change: it is
                // used once but not kept, so the next lookup resolves again
                if (invalidationsBefore == invalidations) {
                    cache.put(loader, new SoftReference<>(value));
                }
            }
        }
        return value;
    }

    private List<BeanIntrospectionFallback> resolveFallbacks(ClassLoader classLoader) {
        List<BeanIntrospectionFallback> resolvedFallbacks = SoftServiceLoader.load(BeanIntrospectionFallback.class, classLoader).collectAll();
        OrderUtil.sort(resolvedFallbacks);
        return List.copyOf(resolvedFallbacks);
    }

    private ClassLoader resolveClassLoader() {
        if (useContextClassLoader && Boolean.getBoolean(MICRONAUT_INTROSPECTIONS_USE_CONTEXT_CLASSLOADER)) {
            ClassLoader contextClassLoader = Thread.currentThread().getContextClassLoader();
            if (contextClassLoader != null && (contextClassLoader == classLoader || sharesBeanIntrospectionReference(contextClassLoader))) {
                return contextClassLoader;
            }
        }
        return classLoader;
    }

    /**
     * Whether the given class loader resolves {@link BeanIntrospectionReference} to this class' own, so that the
     * introspections and fallbacks it lists as services can be used here. A class loader that fails to answer, as a
     * restricted or custom class loader may with any runtime exception, is taken as not sharing them.
     *
     * @param otherClassLoader The class loader
     * @return Whether it shares the introspection types of this class
     */
    private static boolean sharesBeanIntrospectionReference(ClassLoader otherClassLoader) {
        try {
            return Class.forName(BeanIntrospectionReference.class.getName(), false, otherClassLoader) == BeanIntrospectionReference.class;
        } catch (ClassNotFoundException | RuntimeException | LinkageError e) {
            return false;
        }
    }

    /**
     * The introspections keyed by name, in a {@link HashMap}. {@link #findIntrospections(Predicate)} and
     * {@link #findIntrospectedTypes(Predicate)} iterate this map, so its order is what they return: a {@code HashMap}
     * of names iterates the same way on every run, where a {@code Map.copyOf} is randomized per JVM. The order is
     * kept as it was before the map was made immutable, since consumers came to depend on it.
     */
    private ResolvedIntrospections resolveOtherIntrospections(ClassLoader classLoader) {
        return new ResolvedIntrospections(resolveIntrospections(classLoader), new ConcurrentHashMap<>());
    }

    private Map<String, BeanIntrospectionReference<Object>> resolveIntrospections(ClassLoader classLoader) {
        List<BeanIntrospectionReference<Object>> beanIntrospectionReferences = BeanIntrospectionProviders.get().provide(classLoader);
        Map<String, BeanIntrospectionReference<Object>> resolvedIntrospectionMap = CollectionUtils.newHashMap(beanIntrospectionReferences.size());
        for (BeanIntrospectionReference<Object> reference : beanIntrospectionReferences) {
            resolvedIntrospectionMap.put(reference.getName(), reference);
        }
        return Collections.unmodifiableMap(resolvedIntrospectionMap);
    }

    /**
     * Resolved introspection references for a class loader: {@code byName} preserves the stable {@link HashMap}
     * iteration order, while {@code byType} caches verified {@link Class} identity hits for fast repeat lookups.
     *
     * @param byName Unmodifiable map of introspections keyed by bean class name
     * @param byType Concurrent cache of verified {@link Class} identity lookups
     */
    private record ResolvedIntrospections(
        Map<String, BeanIntrospectionReference<Object>> byName,
        ConcurrentHashMap<Class<?>, BeanIntrospectionReference<Object>> byType
    ) {
    }

    /**
     * The view returned by {@link #withoutFallbacks()}: the same index of generated introspections, never a fallback.
     */
    private final class GeneratedOnly implements BeanIntrospector {

        @Override
        public Collection<BeanIntrospection<Object>> findIntrospections(Predicate<? super BeanIntrospectionReference<?>> filter) {
            return DefaultBeanIntrospector.this.findIntrospections(filter);
        }

        @Override
        public Collection<Class<?>> findIntrospectedTypes(Predicate<? super BeanIntrospectionReference<?>> filter) {
            return DefaultBeanIntrospector.this.findIntrospectedTypes(filter);
        }

        @Override
        public Optional<Class<?>> findIntrospectedType(String name) {
            return DefaultBeanIntrospector.this.findIntrospectedType(name);
        }

        @Override
        public <T> Optional<BeanIntrospection<T>> findIntrospection(Class<T> beanType) {
            return DefaultBeanIntrospector.this.findIntrospection(beanType, false);
        }

        @Override
        public BeanIntrospector withoutFallbacks() {
            return this;
        }
    }
}

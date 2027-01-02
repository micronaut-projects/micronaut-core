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
package io.micronaut.context;

import io.micronaut.context.exceptions.BeanContextException;
import io.micronaut.core.annotation.Internal;
import org.jspecify.annotations.Nullable;
import io.micronaut.core.type.Argument;
import io.micronaut.core.util.ArgumentUtils;
import io.micronaut.core.util.ObjectUtils;
import io.micronaut.inject.BeanDefinition;
import io.micronaut.inject.BeanIdentifier;
import io.micronaut.inject.ProxyBeanDefinition;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The singleton scope implementation.
 *
 * @author Denis Stepanov
 * @since 3.5.0
 */
@Internal
final class SingletonScope {

    /**
     * Sentinel returned by {@link #findLookedUpBeanOrMissing(Class, long)} when a lookup confirmed
     * no bean exists for the requested type in the current epoch.
     */
    static final Object MISSING_SINGLETON = new Object();

    /**
     * The locks used to prevent re-creating of the same singleton. A lock stays until the singleton is registered,
     * across any creation of it that failed.
     */
    private final Map<Object, Object> singletonsInCreationLocks = new ConcurrentHashMap<>(5, 1);

    /**
     * The main collection storing registrations for {@link BeanDefinition}.
     */
    private final Map<Object, BeanRegistration> singletonByBeanDefinition = new ConcurrentHashMap<>(100);

    /**
     * Index collection to retrieve a registration by {@link Argument} and {@link Qualifier}.
     */
    private final Map<DefaultBeanContext.BeanKey, BeanRegistration> singletonByArgumentAndQualifier = new ConcurrentHashMap<>(100);

    /**
     * The registrations made explicitly, rather than by creating a candidate, by the identity of their definition.
     */
    private final Map<Object, BeanRegistration<?>> explicitByBeanDefinition = new ConcurrentHashMap<>(16);

    /**
     * The plain singletons full lookups resolved, by the key of the lookup, so that the next lookup is one probe.
     * Kept apart from {@link #singletonByArgumentAndQualifier} as it is dropped whenever the candidates may change.
     */
    private final Map<DefaultBeanContext.BeanKey<?>, LookedUp> singletonByLookup = new ConcurrentHashMap<>(64);

    /**
     * Plain unqualified, non-generic singletons resolved by exact {@link Class} key, avoiding {@link Argument} and
     * {@link DefaultBeanContext.BeanKey} allocation on {@code getBean(Class)} / {@code findBean(Class)}.
     */
    private final Map<Class<?>, LookedUp> singletonByClass = new ConcurrentHashMap<>(64);

    <T> BeanRegistration<T> getOrCreate(DefaultBeanContext beanContext,
                                        @Nullable BeanResolutionContext resolutionContext,
                                        BeanDefinition<T> definition,
                                        Argument<T> beanType,
                                        @Nullable Qualifier<T> qualifier) {
        BeanRegistration<T> beanRegistration = findBeanRegistration(definition, beanType, qualifier);
        if (beanRegistration != null) {
            return beanRegistration;
        }
        Object identity = BeanDefinitionIdentity.of(definition);
        Object lock = singletonsInCreationLocks.computeIfAbsent(identity, beanDefinitionIdentity -> new Object());
        // The monitor below is held through initialization, so a thread blocked on it must be visible to the
        // other scopes: if the thread initializing this singleton is itself waiting for a bean this thread is
        // creating (for example a @Refreshable bean whose creation resolves this singleton, while this
        // singleton's @PostConstruct resolves that refreshable bean), blocking here would deadlock. Record the
        // wait in the shared graph and fail instead when it would close such a cycle. The wait is recorded even
        // if no creator is registered yet, so a creator that starts after this check still sees the edge.
        Object creationKey = new SingletonCreationKey(this, identity);
        Thread current = Thread.currentThread();
        boolean waitRecorded = false;
        if (BeanCreationWaitGraph.creatorOf(creationKey) != current) {
            if (!BeanCreationWaitGraph.registerWait(current, creationKey)) {
                throw new BeanContextException(
                    "Circular bean creation: waiting for singleton " + definition.getBeanType().getName()
                        + " would deadlock with a concurrent creation that is waiting on this thread");
            }
            waitRecorded = true;
        }
        try {
            synchronized (lock) {
                if (waitRecorded) {
                    // No longer blocked: nested creations on this thread record their own waits.
                    BeanCreationWaitGraph.unregisterWait(current);
                    waitRecorded = false;
                }
                BeanRegistration<T> existingRegistration = singletonByBeanDefinition.get(identity);
                if (existingRegistration != null) {
                    singletonsInCreationLocks.remove(identity, lock);
                    return existingRegistration;
                }
                // Only the outermost creation of this singleton on this thread owns the creator entry: a factory
                // that reenters the lookup of its own unpublished bean and catches the inner failure must not
                // remove the entry while the outer invocation still holds the lock, or a later wait for a bean
                // whose creator is blocked on this singleton would no longer see the cycle.
                boolean outermostCreation = BeanCreationWaitGraph.creatorOf(creationKey) != current;
                if (outermostCreation) {
                    BeanCreationWaitGraph.registerCreator(creationKey, current);
                }
                try {
                    long shutdownPhase = beanContext.shutdownPhase();
                    BeanRegistration<T> newRegistration = beanContext.createRegistration(resolutionContext, beanType, qualifier, definition, false);
                    registerSingletonBean(newRegistration, qualifier, false);
                    beanContext.singletonPublished(newRegistration, shutdownPhase);
                    // The lock is only let go of once the registration is in the map. A creation that threw keeps it,
                    // so that the threads blocked on it and the ones yet to arrive contend for the same object: were it
                    // removed, a newcomer would get a fresh lock and create the singleton alongside a waiter on the old one.
                    singletonsInCreationLocks.remove(identity, lock);
                    return newRegistration;
                } finally {
                    if (outermostCreation) {
                        BeanCreationWaitGraph.finishCreation(creationKey, current);
                    }
                }
            }
        } finally {
            if (waitRecorded) {
                BeanCreationWaitGraph.unregisterWait(current);
            }
        }
    }

    /**
     * Register singleton.
     *
     * @param registration The bean registration
     * @param qualifier    The qualifier
     * @param <T>          The singleton type
     * @return The new registration
     */
    <T> BeanRegistration<T> registerSingletonBean(BeanRegistration<T> registration, @Nullable Qualifier qualifier) {
        return registerSingletonBean(registration, qualifier, true);
    }

    <T> BeanRegistration<T> registerSingletonBean(BeanRegistration<T> registration,
                                                 @Nullable Qualifier qualifier,
                                                 boolean explicit) {

        BeanDefinition<T> beanDefinition = registration.beanDefinition;
        Object identity = BeanDefinitionIdentity.of(beanDefinition);
        registration.active = true;
        BeanRegistration<?> previous = singletonByBeanDefinition.put(identity, registration);
        if (previous != null && previous != registration) {
            previous.active = false;
        }
        if (explicit) {
            explicitByBeanDefinition.put(identity, registration);
        } else {
            explicitByBeanDefinition.remove(identity);
        }
        if (!beanDefinition.isSingleton()) {
            // In some cases you can register an instance of non-singleton bean and expect it act as a singleton
            // Current test `RegisterSingletonSpec "test register singleton method"` does it because of the present @Inject annotation
            // This might be something to remove in 4.0
            //noinspection unchecked
            DefaultBeanContext.BeanKey<T> beanKey = new DefaultBeanContext.BeanKey<>(beanDefinition, qualifier);
            singletonByArgumentAndQualifier.put(beanKey, registration);
        }
        if (explicit && (beanDefinition instanceof BeanDefinitionDelegate || beanDefinition instanceof RuntimeBeanDefinition<T>)) {
            // An explicit registration overrides lookups; creating a candidate must not bypass candidate selection.
            DefaultBeanContext.BeanKey<T> beanKey = new DefaultBeanContext.BeanKey<>(beanDefinition, beanDefinition.getDeclaredQualifier());
            indexByArgumentAndQualifier(beanKey, registration);
            if (beanDefinition instanceof BeanDefinitionDelegate<T> delegate
                && delegate.getDelegate() instanceof ProxyBeanDefinition<T> proxyDefinition) {
                // A lookup by the type and the qualifier is a lookup of the proxy, not of its target
                indexByArgumentAndQualifier(new DefaultBeanContext.BeanKey<>(Argument.of(proxyDefinition.getTargetType()), beanDefinition.getDeclaredQualifier()), registration);
            }
        }
        return registration;
    }

    /**
     * Whether the registration was registered explicitly, as a registered singleton or an adopted one that was, rather
     * than created as a candidate.
     *
     * @param registration The registration
     * @return true if explicit
     */
    boolean isExplicitRegistration(BeanRegistration<?> registration) {
        return explicitByBeanDefinition.get(BeanDefinitionIdentity.of(registration.beanDefinition)) == registration;
    }

    /**
     * Whether the registration is the one held for the definition.
     *
     * @param definition   The definition
     * @param registration The registration
     * @return true if the definition holds the registration
     */
    boolean holds(BeanDefinition<?> definition, BeanRegistration<?> registration) {
        return singletonByBeanDefinition.get(BeanDefinitionIdentity.of(definition)) == registration;
    }

    /**
     * Whether the definitions identify the same singleton.
     *
     * @param first  The first definition
     * @param second The second definition
     * @return true if the identities are equal
     */
    static boolean isSameDefinition(BeanDefinition<?> first, BeanDefinition<?> second) {
        return first == second || BeanDefinitionIdentity.of(first).equals(BeanDefinitionIdentity.of(second));
    }

    /**
     * The singleton a full lookup of the key resolved, while the bean definitions did not change since.
     *
     * @param beanKey The lookup key
     * @param epoch   The current bean definitions epoch
     * @param <T>     The type
     * @return The registration or null
     */
    @SuppressWarnings("unchecked")
    @Nullable
    <T> BeanRegistration<T> findLookedUpSingleton(DefaultBeanContext.BeanKey<T> beanKey, long epoch) {
        LookedUp lookedUp = singletonByLookup.get(beanKey);
        if (lookedUp == null) {
            return null;
        }
        BeanRegistration<T> registration = (BeanRegistration<T>) lookedUp.registration();
        // only an entry of the current epoch and still active: one destroyed, adopted or replaced has active == false
        if (registration == null || lookedUp.epoch() != epoch || !registration.active) {
            singletonByLookup.remove(beanKey, lookedUp);
            return null;
        }
        return registration;
    }

    /**
     * The plain singleton a full unqualified, non-generic lookup of the class resolved, while the bean definitions
     * did not change since.
     *
     * @param beanType The lookup class
     * @param epoch    The current bean definitions epoch
     * @param <T>      The type
     * @return The registration or null
     */
    @SuppressWarnings("unchecked")
    @Nullable
    <T> BeanRegistration<T> findLookedUpSingleton(Class<T> beanType, long epoch) {
        LookedUp lookedUp = singletonByClass.get(beanType);
        if (lookedUp == null) {
            return null;
        }
        BeanRegistration<T> registration = (BeanRegistration<T>) lookedUp.registration();
        if (registration == null) {
            if (lookedUp.epoch() != epoch) {
                singletonByClass.remove(beanType, lookedUp);
            }
            return null;
        }
        if (lookedUp.epoch() != epoch || !registration.active) {
            singletonByClass.remove(beanType, lookedUp);
            return null;
        }
        return registration;
    }

    /**
     * The plain singleton or {@link #MISSING_SINGLETON} sentinel a full unqualified, non-generic lookup of the class
     * resolved, while the bean definitions did not change since.
     *
     * @param beanType The lookup class
     * @param epoch    The current bean definitions epoch
     * @return The singleton bean, {@link #MISSING_SINGLETON} for a cached miss, or {@code null} when not cached
     */
    @Nullable
    Object findLookedUpBeanOrMissing(Class<?> beanType, long epoch) {
        LookedUp lookedUp = singletonByClass.get(beanType);
        if (lookedUp == null) {
            return null;
        }
        if (lookedUp.epoch() != epoch) {
            singletonByClass.remove(beanType, lookedUp);
            return null;
        }
        //noinspection resource
        BeanRegistration<?> registration = lookedUp.registration();
        if (registration == null) {
            return MISSING_SINGLETON;
        }
        if (!registration.active) {
            singletonByClass.remove(beanType, lookedUp);
            return null;
        }
        return registration.bean;
    }

    /**
     * Records a missing unqualified, non-generic class lookup for the given epoch.
     *
     * @param beanType   The lookup class
     * @param epoch      The bean definitions epoch the lookup began at
     * @param maxEntries The most entries the index takes
     */
    void indexMissing(Class<?> beanType, long epoch, int maxEntries) {
        if (singletonByClass.size() < maxEntries) {
            singletonByClass.putIfAbsent(beanType, new LookedUp(null, epoch));
        }
    }

    /**
     * Records the singleton a full lookup of the key resolved.
     *
     * @param beanKey      The lookup key
     * @param registration The registration of a plain singleton
     * @param epoch        The bean definitions epoch the lookup began at
     * @param maxEntries   The most entries the index takes
     * @param <T>          The type
     */
    <T> void indexLookup(DefaultBeanContext.BeanKey<T> beanKey, BeanRegistration<T> registration, long epoch, int maxEntries) {
        if (singletonByLookup.size() >= maxEntries) {
            return;
        }
        Object identity = BeanDefinitionIdentity.of(registration.beanDefinition);
        LookedUp lookedUp = new LookedUp(registration, epoch);
        singletonByLookup.put(beanKey, lookedUp);
        boolean plainClassKey = beanKey.qualifier == null
            && beanKey.beanType.getTypeParameters().length == 0
            && beanKey.beanType.getAnnotationMetadata().isEmpty();
        if (plainClassKey && singletonByClass.size() < maxEntries) {
            singletonByClass.put(beanKey.beanType.getType(), lookedUp);
        }
        if (singletonByBeanDefinition.get(identity) != registration) {
            // destroyed meanwhile: the purge may have run before the put
            singletonByLookup.remove(beanKey, lookedUp);
            if (plainClassKey) {
                singletonByClass.remove(beanKey.beanType.getType(), lookedUp);
            }
        }
    }

    /**
     * Drops the lookups, as the candidates may have changed.
     */
    void clearLookups() {
        singletonByLookup.clear();
        singletonByClass.clear();
    }

    /**
     * Fast check if singleton is present.
     *
     * @param beanType  The bean type
     * @param qualifier The qualifier
     * @param <T>       The singleton type
     * @return true if contains, false doesn't mean the singleton is not present.
     */
    <T> boolean containsBean(Argument<T> beanType, @Nullable Qualifier<T> qualifier) {
        ArgumentUtils.requireNonNull("beanType", beanType);
        return containsBean(new DefaultBeanContext.BeanKey<>(beanType, qualifier));
    }

    /**
     * Fast check if singleton is present, by the key of a lookup.
     *
     * @param beanKey The lookup key
     * @return true if contains, false doesn't mean the singleton is not present.
     */
    boolean containsBean(DefaultBeanContext.BeanKey<?> beanKey) {
        return singletonByArgumentAndQualifier.containsKey(beanKey);
    }

    /**
     * @return Active singleton registrations
     */
    Collection<BeanRegistration> getBeanRegistrations() {
        return singletonByBeanDefinition.values();
    }

    /**
     * @param qualifier The qualifier
     * @return Active singleton registrations by qualifier
     */
    Collection<BeanRegistration<?>> getBeanRegistrations(Qualifier<?> qualifier) {
        List<BeanRegistration<?>> beanRegistrations = new ArrayList<>();
        for (BeanRegistration<?> beanRegistration : singletonByBeanDefinition.values()) {
            BeanDefinition<Object> beanDefinition = (BeanDefinition<Object>) beanRegistration.beanDefinition;
            if (((Qualifier<Object>) qualifier).doesQualify(beanDefinition.getBeanType(), beanDefinition)) {
                beanRegistrations.add(beanRegistration);
            }
        }
        return beanRegistrations;
    }

    /**
     * @param beanType The beanType
     * @param <T>      The bean type
     * @return Active singleton registrations by beanType
     */
    @SuppressWarnings("unchecked")
    <T> Collection<BeanRegistration<T>> getBeanRegistrations(Class<T> beanType) {
        List<BeanRegistration<T>> beanRegistrations = new ArrayList<>();
        for (BeanRegistration<?> beanRegistration : singletonByBeanDefinition.values()) {
            BeanDefinition beanDefinition = beanRegistration.beanDefinition;
            if (beanType.isAssignableFrom(beanDefinition.getBeanType())) {
                beanRegistrations.add((BeanRegistration<T>) beanRegistration);
            }
        }
        return beanRegistrations;
    }

    /**
     * Find active bean registration by provided bean definition and qualifier.
     *
     * @param beanDefinition The beanDefinition
     * @param qualifier      The qualifier
     * @param <T>            The bean type
     * @return found registration or null
     */
    @Nullable
    <T> BeanRegistration<T> findBeanRegistration(BeanDefinition<T> beanDefinition, @Nullable Qualifier<T> qualifier) {
        return findBeanRegistration(beanDefinition, beanDefinition.asArgument(), qualifier);
    }

    /**
     * Find active bean registration by provided identifier.
     *
     * @param identifier The identifier
     * @param <T>        The bean type
     * @return found registration or null
     */
    @Nullable
    <T> BeanRegistration<T> findBeanRegistration(BeanIdentifier identifier) {
        for (BeanRegistration registration : singletonByBeanDefinition.values()) {
            if (registration.identifier.equals(identifier)) {
                return registration;
            }
        }
        return null;
    }

    /**
     * Find active bean registration by provided bean instance.
     *
     * @param bean The bean
     * @param <T>  The bean type
     * @return found registration or null
     */
    @Nullable
    <T> BeanRegistration<T> findBeanRegistration(@Nullable T bean) {
        if (bean == null) {
            return null;
        }
        for (BeanRegistration beanRegistration : singletonByBeanDefinition.values()) {
            if (bean == beanRegistration.getBean()) {
                return beanRegistration;
            }
        }
        return null;
    }

    /**
     * Find active bean registration by provided bean definition.
     *
     * @param definition The
     * @param <T>        The bean type
     * @return found registration or null
     */
    @Nullable
    <T> BeanRegistration<T> findBeanRegistration(BeanDefinition<T> definition) {
        return singletonByBeanDefinition.get(BeanDefinitionIdentity.of(definition));
    }

    /**
     * Find active bean registration by provided bean definition, beanType and qualifier.
     *
     * @param beanDefinition The beanDefinition
     * @param beanType       The beanType
     * @param qualifier      The qualifier
     * @param <T>            The bean type
     * @return found registration or null
     */
    @Nullable
    <T> BeanRegistration<T> findBeanRegistration(BeanDefinition<T> beanDefinition,
                                                 Argument<T> beanType,
                                                 @Nullable Qualifier<T> qualifier) {
        BeanRegistration<T> beanRegistration = singletonByBeanDefinition.get(BeanDefinitionIdentity.of(beanDefinition));
        if (beanRegistration == null) {
            beanRegistration = findCachedSingletonBeanRegistration(beanType, qualifier);
            if (beanRegistration != null && isProxyOf(beanRegistration.beanDefinition, beanDefinition)) {
                // the proxy of the same type and qualifier, not the target that is being looked up
                return null;
            }
        }
        return beanRegistration;
    }

    private <T> void indexByArgumentAndQualifier(DefaultBeanContext.BeanKey<T> beanKey, BeanRegistration<T> registration) {
        // A proxy and its target share the type and the qualifier. Whichever is created first, the key
        // stands for the proxy, which a target created after it (a proxy resolving it lazily) must not replace
        singletonByArgumentAndQualifier.merge(beanKey, registration, (existing, added) ->
            isProxyOf(existing.beanDefinition, added.beanDefinition) ? existing : added);
    }

    private static boolean isProxyOf(BeanDefinition<?> proxy, BeanDefinition<?> target) {
        return proxy.isProxy() && !target.isProxy();
    }

    /**
     * Find cached singleton registration by beanType and qualifier.
     * <p>
     * If the result is null it doesn't mean singleton is not present.
     *
     * @param beanType  The bean type
     * @param qualifier The qualifier
     * @param <T>       The type
     * @return found registration.
     */
    @Nullable
    <T> BeanRegistration<T> findCachedSingletonBeanRegistration(Argument<T> beanType, @Nullable Qualifier<T> qualifier) {
        return findCachedSingletonBeanRegistration(new DefaultBeanContext.BeanKey<>(beanType, qualifier));
    }

    /**
     * Find cached singleton registration by the key of a lookup.
     * <p>
     * If the result is null it doesn't mean singleton is not present.
     *
     * @param beanKey The lookup key
     * @param <T>     The type
     * @return found registration.
     */
    @Nullable
    <T> BeanRegistration<T> findCachedSingletonBeanRegistration(DefaultBeanContext.BeanKey<T> beanKey) {
        BeanRegistration<T> beanRegistration = singletonByArgumentAndQualifier.get(beanKey);
        if (beanRegistration != null && beanRegistration.bean != null) {
            return beanRegistration;
        }
        return null;
    }

    /**
     * Find cached singleton registration's bean definition by beanType and qualifier.
     * <p>
     * If the result is null it doesn't mean singleton is not present.
     *
     * @param beanType  The bean type
     * @param qualifier The qualifier
     * @param <T>       The type
     * @return found registration's bean definition.
     */
    @Nullable
    <T> BeanDefinition<T> findCachedSingletonBeanDefinition(Argument<T> beanType, @Nullable Qualifier<T> qualifier) {
        BeanRegistration<T> reg = findCachedSingletonBeanRegistration(beanType, qualifier);
        if (reg != null) {
            return reg.getBeanDefinition();
        }
        return null;
    }

    /**
     * Purge cached instances by {@link BeanDefinition} and an instance.
     *
     * @param beanDefinition The bean definition
     * @param bean           The bean
     * @param <T>            The bean type
     */
    @SuppressWarnings({"ReferenceEquality", "resource"}) // A detached instance must not evict a scoped instance of the same definition.
    synchronized <T> void purgeCacheForBeanInstance(BeanDefinition<T> beanDefinition, T bean) {
        // only the registration of this instance: another instance registered under the same definition
        // (one adopted from a previous context displacing a retained one, or the reverse) stays
        Object definitionIdentity = BeanDefinitionIdentity.of(beanDefinition);
        singletonByBeanDefinition.computeIfPresent(definitionIdentity, (identity, registration) -> {
            if (registration.bean == bean) {
                registration.active = false;
                return null;
            }
            return registration;
        });
        explicitByBeanDefinition.computeIfPresent(definitionIdentity, (identity, registration) -> registration.bean == bean ? null : registration);
        singletonByArgumentAndQualifier.entrySet().removeIf(entry -> entry.getKey().beanType.isInstance(bean) && entry.getValue().bean == bean);
        singletonByLookup.values().removeIf(lookedUp -> lookedUp.registration() != null && lookedUp.registration().bean == bean);
        singletonByClass.values().removeIf(lookedUp -> lookedUp.registration() != null && lookedUp.registration().bean == bean);
    }

    /**
     * Cleanup the scope.
     */
    void clear() {
        for (BeanRegistration<?> registration : singletonByBeanDefinition.values()) {
            registration.active = false;
        }
        singletonByBeanDefinition.clear();
        singletonByArgumentAndQualifier.clear();
        explicitByBeanDefinition.clear();
        singletonByLookup.clear();
        singletonByClass.clear();
        singletonsInCreationLocks.clear();
    }

    /**
     * The bean definition identity implementation.
     *
     * @author Denis Stepanov
     * @since 3.5.0
     */
    private interface BeanDefinitionIdentity {

        /**
         * The key of a definition. A generated definition is keyed by its class, which compares by identity, as
         * there may be several instances of it: no key object is allocated on the lookup path.
         *
         * @param beanDefinition The bean definition
         * @return The key
         */
        static Object of(BeanDefinition<?> beanDefinition) {
            if (beanDefinition instanceof BeanDefinitionDelegate<?> definitionDelegate) {
                Object identity = definitionDelegate.singletonIdentity;
                if (identity == null) {
                    identity = new BeanDefinitionDelegatedIdentity(definitionDelegate);
                    definitionDelegate.singletonIdentity = identity;
                }
                return identity;
            } else if (beanDefinition instanceof RuntimeBeanDefinition<?> runtimeBeanDefinition) {
                return new RuntimeBeanDefinitionIdentity(runtimeBeanDefinition);
            }
            return beanDefinition.getClass();
        }

    }

    /**
     * Simple key object that compares {@link BeanDefinitionDelegate}s by its class name and attributes.
     *
     * @since 3.5.0
     */
    private static final class BeanDefinitionDelegatedIdentity implements BeanDefinitionIdentity {

        private final Object definitionIdentity;
        private final @Nullable Qualifier<?> qualifier;

        BeanDefinitionDelegatedIdentity(BeanDefinitionDelegate<?> beanDefinitionDelegate) {
            this.definitionIdentity = BeanDefinitionIdentity.of(beanDefinitionDelegate.definition);
            this.qualifier = beanDefinitionDelegate.getDeclaredQualifier();
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (o == null || getClass() != o.getClass()) {
                return false;
            }
            BeanDefinitionDelegatedIdentity that = (BeanDefinitionDelegatedIdentity) o;
            return definitionIdentity.equals(that.definitionIdentity) && Objects.equals(qualifier, that.qualifier);
        }

        @Override
        public int hashCode() {
            return ObjectUtils.hash(definitionIdentity, qualifier);
        }
    }

    /**
     * Simple key object that compares {@link BeanDefinitionDelegate}s by its class name and attributes.
     *
     * @since 3.5.0
     */
    private static final class RuntimeBeanDefinitionIdentity implements BeanDefinitionIdentity {

        private final RuntimeBeanDefinition<?> beanDefinition;

        RuntimeBeanDefinitionIdentity(RuntimeBeanDefinition<?> beanDefinition) {
            this.beanDefinition = beanDefinition;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (o == null || getClass() != o.getClass()) {
                return false;
            }
            RuntimeBeanDefinitionIdentity that = (RuntimeBeanDefinitionIdentity) o;
            if (beanDefinition.getBeanType() != that.beanDefinition.getBeanType()) {
                return false;
            }
            return beanDefinition.getBeanDefinitionName().equals(that.beanDefinition.getBeanDefinitionName());
        }

        @Override
        public int hashCode() {
            return beanDefinition.getBeanDefinitionName().hashCode();
        }
    }

    /**
     * The key identifying one singleton creation in the {@link BeanCreationWaitGraph}: the scope instance keeps
     * creations in different contexts apart, and the identity is the one the creation lock is keyed by.
     *
     * @param scope    The scope creating the singleton
     * @param identity The bean definition identity of the singleton
     */
    private record SingletonCreationKey(SingletonScope scope, Object identity) {
    }

    /**
     * A singleton a full lookup resolved, with the bean definitions epoch the lookup began at.
     *
     * @param registration The registration
     * @param epoch        The epoch
     */
    private record LookedUp(@Nullable BeanRegistration<?> registration, long epoch) {
    }
}

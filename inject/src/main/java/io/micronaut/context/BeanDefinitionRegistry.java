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

import io.micronaut.context.exceptions.NoSuchBeanException;
import io.micronaut.core.annotation.Experimental;
import org.jspecify.annotations.Nullable;
import io.micronaut.core.type.Argument;
import io.micronaut.core.util.ArgumentUtils;
import io.micronaut.inject.BeanConfiguration;
import io.micronaut.inject.BeanDefinition;
import io.micronaut.inject.BeanDefinitionReference;
import io.micronaut.inject.DelegatingBeanDefinition;
import io.micronaut.inject.ProxyBeanDefinition;

import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * <p>Core bean definition registry interface containing methods to find {@link BeanDefinition} instances.</p>
 *
 * @author Graeme Rocher
 * @since 1.0
 */
public interface BeanDefinitionRegistry {

    /**
     * Return whether the bean of the given type is contained within this context.
     *
     * @param beanType  The bean type
     * @param qualifier The qualifier for the bean
     * @param <T>       The concrete type
     * @return True if it is
     */
    <T> boolean containsBean(Class<T> beanType, @Nullable Qualifier<T> qualifier);

    /**
     * Return whether the bean of the given type is contained within this context.
     *
     * @param beanType  The bean type
     * @param qualifier The qualifier for the bean
     * @param <T>       The concrete type
     * @return True if it is
     * @since 3.0.0
     */
    default <T> boolean containsBean(Argument<T> beanType, @Nullable Qualifier<T> qualifier) {
        return containsBean(
                Objects.requireNonNull(beanType, "Bean type cannot be null").getType(),
                qualifier
        );
    }

    /**
     * Return whether the bean of the given type is contained within this context.
     *
     * @param beanType  The bean type
     * @param <T>       The concrete type
     * @return True if it is
     * @since 3.0.0
     */
    default <T> boolean containsBean(Argument<T> beanType) {
        return containsBean(
                Objects.requireNonNull(beanType, "Bean type cannot be null"),
                null
        );
    }

    /**
     * Registers a bean configuration. This allows disabling a set of beans based on a condition.
     *
     * @param configuration The configuration
     * @return The registry
     * @since 4.8.0
     */
    @Experimental
    default BeanDefinitionRegistry registerBeanConfiguration(BeanConfiguration configuration) {
        throw new UnsupportedOperationException("This implementation of BeanDefinitionRegistry doesn't support runtime registration of bean configurations");
    }

    /**
     * Registers a new reference at runtime. Not that registering beans can impact
     * the object graph therefore should this should be done as soon as possible prior to
     * the creation of other beans preferably with a high priority {@link io.micronaut.context.annotation.Context} scope bean.
     *
     * @param definition The reference.
     * @return The registry
     * @param <B> The bean type
     * @since 3.6.0
     */
    @Experimental
    default <B> BeanDefinitionRegistry registerBeanDefinition(RuntimeBeanDefinition<B> definition) {
        throw new UnsupportedOperationException("This implementation of BeanDefinitionRegistry doesn't support runtime registration of bean definitions");
    }


    /**
     * <p>Registers a new singleton bean at runtime. This method expects that the bean definition data will have been
     * compiled ahead of time.</p>
     *
     * <p>If bean definition data is found and {@code inject} is {@code true}, the method will perform dependency
     * injection on the instance followed by invoking any {@link jakarta.annotation.PostConstruct} hooks. If
     * {@code inject} is {@code false}, both are skipped.</p>
     *
     * <p>If no bean definition data is found the bean is registered as is.</p>
     *
     * @param type      The bean type
     * @param singleton The singleton bean
     * @param qualifier The bean qualifier
     * @param inject    Whether the singleton should be injected (defaults to true)
     * @param <T>       The concrete type
     * @return This bean context
     */
    <T> BeanDefinitionRegistry registerSingleton(
        Class<T> type,
        T singleton,
        @Nullable
        Qualifier<T> qualifier,
        boolean inject
    );

    /**
     * Obtain a bean configuration by name.
     *
     * @param configurationName The configuration name
     * @return An optional with the configuration either present or not
     */
    Optional<BeanConfiguration> findBeanConfiguration(String configurationName);

    /**
     * Obtain a {@link BeanDefinition} for the given type.
     *
     * @param beanType  The type
     * @param qualifier The qualifier
     * @param <T>       The concrete type
     * @return An {@link Optional} of the bean definition
     * @throws io.micronaut.context.exceptions.NonUniqueBeanException When multiple possible bean definitions exist
     *                                                                for the given type
     */
    <T> Optional<BeanDefinition<T>> findBeanDefinition(Class<T> beanType, @Nullable Qualifier<T> qualifier);

    /**
     * Obtain a {@link BeanDefinition} for the given type.
     *
     * @param beanType  The potentially parameterized type
     * @param qualifier The qualifier
     * @param <T>       The concrete type
     * @return An {@link Optional} of the bean definition
     * @throws io.micronaut.context.exceptions.NonUniqueBeanException When multiple possible bean definitions exist
     *                                                                for the given type
     * @since 3.0.0
     */
    default <T> Optional<BeanDefinition<T>> findBeanDefinition(Argument<T> beanType, @Nullable Qualifier<T> qualifier) {
        return findBeanDefinition(
                Objects.requireNonNull(beanType, "Bean type cannot be null").getType(),
                qualifier
        );
    }

    /**
     * Obtain a {@link BeanDefinition} for the given type.
     *
     * @param beanType  The potentially parameterized type
     * @param <T>       The concrete type
     * @return An {@link Optional} of the bean definition
     * @throws io.micronaut.context.exceptions.NonUniqueBeanException When multiple possible bean definitions exist
     *                                                                for the given type
     * @since 3.0.0
     */
    default <T> Optional<BeanDefinition<T>> findBeanDefinition(Argument<T> beanType) {
        return findBeanDefinition(beanType, null);
    }

    /**
     * Select among candidate bean definitions the caller has already chosen, with the rules a lookup by type
     * applies once it has collected its candidates, so that a selection made by other rules and an injection
     * point agree on the bean they pick. The candidates are not looked up, filtered or checked against the
     * bean type, and nothing is cached: the caller chose them, and this method only picks among them.
     *
     * <p>The first rule that singles out one candidate decides, in this precedence:</p>
     * <ol>
     *     <li>The {@link io.micronaut.context.annotation.Primary} candidates, where there are any: the
     *     later rules apply to them alone.</li>
     *     <li>The choice of the {@link BeanResolutionCustomizer#resolveNonUniqueBean} of the context.</li>
     *     <li>The candidates that are not {@link io.micronaut.context.annotation.Secondary}. Where every
     *     candidate is secondary they all stay in.</li>
     *     <li>The candidate of the highest precedence by {@link io.micronaut.core.order.Ordered} order, unless
     *     it shares its order with the next one.</li>
     *     <li>The candidate that is the {@link io.micronaut.context.annotation.DefaultImplementation} the
     *     first remaining candidate declares.</li>
     *     <li>The one candidate whose bean type is exactly the requested type.</li>
     * </ol>
     *
     * <p>The result is one definition when a rule decides, and otherwise the candidates the rules left,
     * so that the caller can tell ambiguity from a choice without an exception. One candidate or none is
     * returned as it is. When the requested type is not known the customizer and the exact type are not
     * consulted, and the customizer is told of no qualifier.</p>
     *
     * <p>A lookup by type applies these rules to the candidates its qualifier left and then decides what is
     * still left in ways this method does not: candidates that are all secondary are a
     * {@link io.micronaut.context.exceptions.NonUniqueBeanException} whatever the qualifier, otherwise
     * {@link io.micronaut.context.annotation.Any} takes the first, a {@link io.micronaut.context.annotation.EachProperty}
     * bean is matched by its name, and anything else is a {@code NonUniqueBeanException}. A caller of this
     * method decides those for itself.</p>
     *
     * @param beanType   The requested bean type, or {@code null} when it is not known
     * @param candidates The candidate definitions to choose among
     * @param <T>        The bean type
     * @return The one definition the rules picked, or the candidates they left
     * @since 5.3.0
     */
    @Experimental
    default <T> List<BeanDefinition<T>> selectAmong(@Nullable Argument<T> beanType, Collection<BeanDefinition<T>> candidates) {
        return BeanSelection.select(beanType, null, candidates, BeanResolutionCustomizer.DEFAULT);
    }

    /**
     * Obtain a {@link BeanRegistration} for the given bean.
     *
     * @param bean The bean
     * @param <T>       The concrete type
     * @return An {@link Optional} of the bean definition
     * @throws io.micronaut.context.exceptions.NonUniqueBeanException When multiple possible bean definitions exist
     *                                                                for the given type
     */
    <T> Optional<BeanRegistration<T>> findBeanRegistration(T bean);

    /**
     * Obtain a {@link BeanDefinition} for the given bean.
     *
     * @param bean The bean
     * @param <T>       The concrete type
     * @return An {@link Optional} of the bean definition
     * @throws io.micronaut.context.exceptions.NonUniqueBeanException When multiple possible bean definitions exist
     *                                                                for the given type
     * @since 4.3.0
     */
    default <T> Optional<BeanDefinition<T>> findBeanDefinition(T bean) {
        return findBeanRegistration(bean).map(BeanRegistration::getBeanDefinition);
    }


    /**
     * Obtain a {@link BeanDefinition} for the given type.
     *
     * @param beanType The type
     * @param <T>      The concrete type
     * @return An {@link Optional} of the bean definition
     * @throws io.micronaut.context.exceptions.NonUniqueBeanException When multiple possible bean definitions exist
     *                                                                for the given type
     */
    <T> Collection<BeanDefinition<T>> getBeanDefinitions(Class<T> beanType);

    /**
     * Obtain a {@link BeanDefinition} for the given type.
     *
     * @param beanType The type
     * @param <T>      The concrete type
     * @return An {@link Optional} of the bean definition
     * @throws io.micronaut.context.exceptions.NonUniqueBeanException When multiple possible
     * bean definitions exist for the given type
     * @since 3.0.0
     */
    default <T> Collection<BeanDefinition<T>> getBeanDefinitions(Argument<T> beanType) {
        Objects.requireNonNull(beanType, "Bean type cannot be null");
        return getBeanDefinitions(beanType.getType(), null);
    }

    /**
     * Obtain a {@link BeanDefinition} for the given type.
     *
     * @param beanType The type
     * @param qualifier The qualifier
     * @param <T>      The concrete type
     * @return An {@link Optional} of the bean definition
     * @throws io.micronaut.context.exceptions.NonUniqueBeanException When multiple possible bean definitions exist
     *                                                                for the given type
     */
    <T> Collection<BeanDefinition<T>> getBeanDefinitions(Class<T> beanType, @Nullable Qualifier<T> qualifier);

    /**
     * Obtain a {@link BeanDefinition} for the given type.
     *
     * @param beanType The type
     * @param qualifier The qualifier
     * @param <T>      The concrete type
     * @return An {@link Optional} of the bean definition
     * @throws io.micronaut.context.exceptions.NonUniqueBeanException When multiple possible
     * bean definitions exist for the given type
     * @since 3.0.0
     */
    default <T> Collection<BeanDefinition<T>> getBeanDefinitions(Argument<T> beanType, @Nullable Qualifier<T> qualifier) {
        Objects.requireNonNull(beanType, "Bean type cannot be null");
        return getBeanDefinitions(beanType.getType(), qualifier);
    }


    /**
     * Get all of the {@link BeanDefinition} for the given qualifier.
     *
     * @param qualifier The qualifier
     * @return The bean definitions
     */
    Collection<BeanDefinition<Object>> getBeanDefinitions(Qualifier<Object> qualifier);

    /**
     * Get all registered {@link BeanDefinition}.
     *
     * @return The bean definitions
     */
    Collection<BeanDefinition<Object>> getAllBeanDefinitions();

    /**
     * Get all enabled {@link BeanDefinitionReference}.
     *
     * @return The bean definitions
     */
    Collection<BeanDefinitionReference<Object>> getBeanDefinitionReferences();

    /**
     * Get all disabled {@link DisabledBean}.
     *
     * @return The disabled bean definitions
     * @since 4.0.0
     */
    default Collection<DisabledBean<?>> getDisabledBeans() {
        return Collections.emptyList();
    }

    /**
     * Find active {@link jakarta.inject.Singleton} beans for the given qualifier. Note that
     * this method can return multiple registrations for a given singleton bean instance since each bean may have multiple qualifiers.
     *
     * @param qualifier The qualifier
     * @return The beans
     */
    Collection<BeanRegistration<?>> getActiveBeanRegistrations(Qualifier<?> qualifier);

    /**
     * Find active {@link jakarta.inject.Singleton} beans for the given bean type. Note that
     * this method can return multiple registrations for a given singleton bean instance since each bean may have multiple qualifiers.
     *
     * <p>The registrations are not sorted; use {@link #getBeanRegistrations(Class)} for an ordered result.</p>
     *
     * @param beanType The bean type
     * @param <T>      The concrete type
     * @return The beans
     */
    <T> Collection<BeanRegistration<T>> getActiveBeanRegistrations(Class<T> beanType);

    /**
     * Find and if necessary initialize {@link jakarta.inject.Singleton} beans for the given bean type, returning all the active registrations. Note that
     * this method can return multiple registrations for a given singleton bean instance since each bean may have multiple qualifiers.
     *
     * <p>The registrations are sorted by {@link io.micronaut.core.order.Ordered#getOrder() order}, as for an
     * injected {@code List}. Registrations with the same order keep their definition order, which depends on the
     * class path.</p>
     *
     * @param beanType The bean type
     * @param <T>      The concrete type
     * @return The beans
     */
    <T> Collection<BeanRegistration<T>> getBeanRegistrations(Class<T> beanType);

    /**
     * Find and if necessary initialize {@link jakarta.inject.Singleton} beans for the given bean type, returning all the active registrations. Note that
     * this method can return multiple registrations for a given singleton bean instance since each bean may have multiple qualifiers.
     *
     * <p>The registrations are sorted by {@link io.micronaut.core.order.Ordered#getOrder() order}, as for an
     * injected {@code List}. Registrations with the same order keep their definition order, which depends on the
     * class path.</p>
     *
     * @param beanType The bean type
     * @param qualifier The qualifier
     * @param <T>      The concrete type
     * @return The beans
     * @since 2.4.0
     */
    <T> Collection<BeanRegistration<T>> getBeanRegistrations(Class<T> beanType, @Nullable Qualifier<T> qualifier);

    /**
     * Find and if necessary initialize {@link jakarta.inject.Singleton} beans for the given bean type, returning all the active registrations. Note that
     * this method can return multiple registrations for a given singleton bean instance since each bean may have multiple qualifiers.
     *
     * <p>The registrations are sorted by {@link io.micronaut.core.order.Ordered#getOrder() order}, as for an
     * injected {@code List}. Registrations with the same order keep their definition order, which depends on the
     * class path.</p>
     *
     * @param beanType The bean type
     * @param qualifier The qualifier
     * @param <T>      The concrete type
     * @return The beans
     * @since 3.0.0
     */
    default <T> Collection<BeanRegistration<T>> getBeanRegistrations(Argument<T> beanType, @Nullable Qualifier<T> qualifier) {
        return getBeanRegistrations(
                Objects.requireNonNull(beanType, "Bean type cannot be null").getType(),
                qualifier
        );
    }

    /**
     * Find a bean registration for the given bean type and optional qualifier.
     *
     * @param beanType The bean type
     * @param qualifier The qualifier
     * @param <T>      The concrete type
     * @return The bean registration
     * @throws NoSuchBeanException if the bean doesn't exist
     * @since 2.4.0
     */
    <T> BeanRegistration<T> getBeanRegistration(Class<T> beanType, @Nullable Qualifier<T> qualifier);

    /**
     * Find a bean registration for the given bean type and optional qualifier.
     *
     * @param beanType The potentially parameterized bean type
     * @param qualifier The qualifier
     * @param <T>      The concrete type
     * @return The bean registration
     * @throws NoSuchBeanException if the bean doesn't exist
     * @since 3.0.0
     */
    default <T> BeanRegistration<T> getBeanRegistration(Argument<T> beanType, @Nullable Qualifier<T> qualifier) {
        return getBeanRegistration(
                Objects.requireNonNull(beanType, "Bean type cannot be null").getType(),
                qualifier
        );
    }

    /**
     * Find a bean registration for the given bean definition.
     *
     * <p>A definition declared with {@link io.micronaut.context.annotation.Any @Any} is resolved for no qualifier, as a
     * lookup by type without a qualifier resolves it when it picks the definition: a factory of it sees no qualifier,
     * and its scope holds the bean under no qualifier, so a singleton is the one that lookup returns. Since 5.3.0;
     * before, it was resolved for the any qualifier, and a singleton of it was held apart from the one of that
     * lookup.</p>
     *
     * @param beanDefinition The bean definition
     * @param <T>            The concrete type
     * @return The bean registration
     * @throws NoSuchBeanException if the bean doesn't exist
     * @since 3.5.0
     */
    <T> BeanRegistration<T> getBeanRegistration(BeanDefinition<T> beanDefinition);

    /**
     * Find a bean registration for the given bean definition, resolved as the given bean type.
     *
     * <p>The registration is the one {@link #getBeanRegistration(Argument, Qualifier)} returns for the bean type when
     * its lookup picks this definition, without the lookup: the caller has already chosen the definition, and no
     * other candidate is considered. The bean is resolved in the scope of the definition, and for the qualifier
     * {@link #getBeanRegistration(BeanDefinition)} resolves it for: the definition's declared qualifier, or no
     * qualifier for a definition declared with {@link io.micronaut.context.annotation.Any @Any}. What differs from
     * that method is the type the bean is resolved as: a definition that builds its bean from the type it was asked
     * for, such as the one of {@link BeanProvider}, sees the type arguments of the given bean type rather than those
     * of its own type.</p>
     *
     * <p>The definition may be of a subtype of the bean type: a definition of an implementation is resolved as an
     * interface it implements.</p>
     *
     * <p>A bean of a scope is the one an ordinary lookup returns: the definition is resolved under the key its scope
     * holds it by, which is why the registry resolves the definition itself rather than narrowing a lookup with a
     * qualifier, which would become part of that key.</p>
     *
     * @param beanDefinition The bean definition
     * @param beanType       The potentially parameterized bean type to resolve the definition as
     * @param <T>            The concrete type
     * @return The bean registration
     * @throws NoSuchBeanException if the definition is not a candidate for the bean type
     * @since 5.3.0
     */
    <T> BeanRegistration<T> getBeanRegistration(BeanDefinition<? extends T> beanDefinition, Argument<T> beanType);

    /**
     * Find a bean registration for the given bean definition, resolved as the given bean type for the given
     * qualifier, as {@link #getBeanRegistration(BeanDefinition, Argument)} does.
     *
     * <p>A definition declared with {@link io.micronaut.context.annotation.Any @Any} is resolved for the given
     * qualifier, as a lookup by type with that qualifier resolves it when it picks the definition: its bean is held
     * by its scope under that qualifier, and a factory of it sees that qualifier as the one it is created for. Any
     * other definition is resolved with its declared qualifier, the given one is ignored. A qualifier is required: a
     * definition is resolved without one by {@link #getBeanRegistration(BeanDefinition, Argument)}.</p>
     *
     * @param beanDefinition The bean definition
     * @param beanType       The potentially parameterized bean type to resolve the definition as
     * @param qualifier      The qualifier the definition is resolved for
     * @param <T>            The concrete type
     * @return The bean registration
     * @throws NoSuchBeanException if the definition is not a candidate for the bean type
     * @throws NullPointerException if the qualifier is {@code null}
     * @since 5.3.0
     */
    <T> BeanRegistration<T> getQualifiedBeanRegistration(BeanDefinition<? extends T> beanDefinition, Argument<T> beanType,
                                                         Qualifier<T> qualifier);

    /**
     * Obtain the original {@link BeanDefinition} for a {@link io.micronaut.inject.ProxyBeanDefinition}.
     *
     * @param beanType  The type
     * @param qualifier The qualifier
     * @param <T>       The concrete type
     * @return An {@link Optional} of the bean definition
     * @throws io.micronaut.context.exceptions.NonUniqueBeanException When multiple possible bean definitions exist
     *                                                                for the given type
     */
    <T> Optional<BeanDefinition<T>> findProxyTargetBeanDefinition(Class<T> beanType, @Nullable Qualifier<T> qualifier);

    /**
     * Obtain the original {@link BeanDefinition} for a {@link io.micronaut.inject.ProxyBeanDefinition}.
     *
     * @param beanType  The type
     * @param qualifier The qualifier
     * @param <T>       The concrete type
     * @return An {@link Optional} of the bean definition
     * @throws io.micronaut.context.exceptions.NonUniqueBeanException When multiple possible bean definitions exist
     *                                                                for the given type
     */
    default <T> Optional<BeanDefinition<T>> findProxyTargetBeanDefinition(Argument<T> beanType, @Nullable Qualifier<T> qualifier) {
        Objects.requireNonNull(beanType, "Bean type cannot be null");
        return findProxyTargetBeanDefinition(
                beanType.getType(),
                qualifier
        );
    }

    /**
     * Obtain the original {@link BeanDefinition} for a {@link io.micronaut.inject.ProxyBeanDefinition}.
     *
     * @param proxyBeanDefinition  The proxy bean definition
     * @param <T>       The concrete type
     * @return An {@link Optional} of the bean definition
     * @throws io.micronaut.context.exceptions.NonUniqueBeanException When multiple possible bean definitions exist for the given type
     * @since 3.5.0
     */
    default <T> Optional<BeanDefinition<T>> findProxyTargetBeanDefinition(BeanDefinition<T> proxyBeanDefinition) {
        Objects.requireNonNull(proxyBeanDefinition, "Proxy bean definition cannot be null");
        if (proxyBeanDefinition instanceof ProxyBeanDefinition<T> beanDefinition) {
            return findProxyTargetBeanDefinition(
                beanDefinition.getTargetType(),
                proxyBeanDefinition.getDeclaredQualifier()
            );
        }
        return Optional.empty();
    }

    /**
     * Obtain the {@link ProxyBeanDefinition proxy} that stands in front of the given target definition.
     *
     * <p>The registry enumerates a proxy but not its target, so a definition known as the target of a proxy, such as
     * one {@link #findProxyTargetBeanDefinition(BeanDefinition)} returned, can be turned back into the definition
     * the registry resolves for the bean. The proxy is the enabled definition, among those of a type the target
     * exposes, whose {@link ProxyBeanDefinition#getTargetDefinitionType() target definition type} is the compiled
     * class of the given definition. Unlike {@link #findProxyBeanDefinition(Argument, Qualifier)}, which answers the
     * first qualifying proxy of a type whatever it targets, this answers only the proxy of the given target.</p>
     *
     * <p>A {@link DelegatingBeanDefinition}, such as one bean of an {@link io.micronaut.context.annotation.EachBean},
     * is compared by the definition it finally delegates to, and its proxy is the one with the same
     * {@link BeanDefinition#getDeclaredQualifier() declared qualifier}. The round trip is not symmetric there:
     * {@link #findProxyTargetBeanDefinition(BeanDefinition)} answers empty for the delegate of such a proxy. A
     * definition that is not compiled as a class of its own, such as a {@link RuntimeBeanDefinition}, is the target
     * of no proxy, and neither is a proxy itself.</p>
     *
     * @param targetBeanDefinition The definition of the target of a proxy
     * @param <T>                  The bean type
     * @return An {@link Optional} of the proxy definition, empty when no enabled proxy targets the given definition
     * @since 5.3.0
     */
    @Experimental
    default <T> Optional<BeanDefinition<T>> findProxyBeanDefinition(BeanDefinition<T> targetBeanDefinition) {
        Objects.requireNonNull(targetBeanDefinition, "Target bean definition cannot be null");
        BeanDefinition<T> target = unwrapDelegates(targetBeanDefinition);
        if (target instanceof ProxyBeanDefinition<?>
            || target instanceof BeanDefinitionReference<?> reference && !reference.isProxiedBean()) {
            return Optional.empty();
        }
        boolean delegated = target != targetBeanDefinition;
        for (BeanDefinition<T> candidate : getBeanDefinitions(exposedTypeOf(target))) {
            if (unwrapDelegates(candidate) instanceof ProxyBeanDefinition<T> proxyDefinition
                && proxyDefinition.getTargetDefinitionType() == target.getClass()
                && (!delegated || Objects.equals(candidate.getDeclaredQualifier(), targetBeanDefinition.getDeclaredQualifier()))) {
                return Optional.of(candidate);
            }
        }
        return Optional.empty();
    }

    /**
     * The definition a definition finally delegates to, through any number of {@link DelegatingBeanDefinition}s.
     *
     * @param definition The definition
     * @param <T>        The bean type
     * @return The innermost definition, the definition itself when it delegates to none
     */
    private static <T> BeanDefinition<T> unwrapDelegates(BeanDefinition<T> definition) {
        BeanDefinition<T> current = definition;
        while (current instanceof DelegatingBeanDefinition<T> delegating) {
            current = delegating.getTarget();
        }
        return current;
    }

    /**
     * A type the bean of the definition is a candidate of: its bean type, unless the bean is restricted to other
     * {@link BeanDefinition#getExposedTypes() exposed types}, in which case one of those.
     */
    @SuppressWarnings("unchecked")
    private static <T> Argument<T> exposedTypeOf(BeanDefinition<T> definition) {
        Class<T> beanType = definition.getBeanType();
        Set<Class<?>> exposedTypes = definition.getExposedTypes();
        if (exposedTypes.isEmpty() || exposedTypes.contains(beanType)) {
            return Argument.of(beanType);
        }
        return (Argument<T>) Argument.of(exposedTypes.iterator().next());
    }

    /**
     * Obtain the {@link BeanDefinition} that was compiled as the given definition class.
     *
     * <p>Every other lookup on this registry resolves by bean type and qualifier. This one resolves by
     * identity: the compiled definition class itself, such as the one a
     * {@link ProxyBeanDefinition#getTargetDefinitionType() proxy names as its target}. The definition returned
     * is the instance the registry uses for every other lookup, so it can be compared by identity with them.
     * Definitions whose names do not match are never loaded; a matching definition is then verified against
     * the requested class.</p>
     *
     * <p>Only definitions generated at compile time have a class of their own. A
     * {@link RuntimeBeanDefinition} shares its class with every other runtime definition and is not found here.</p>
     *
     * <p>The default walks {@link #getBeanDefinitionReferences()} and loads every reference whose name matches
     * until one of them turns out to be the requested class, so a name shared by two references, as class loaders
     * can make happen, does not hide the definition that was asked for.
     * Whether a definition is enabled can only be decided against a {@link BeanContext}, so a registry that is not
     * one answers with the loaded definition as it is; a registry that is one answers only with an enabled definition.
     * Implementations that cache loaded definitions should override this so the instance returned is the one they
     * resolve elsewhere.</p>
     *
     * @param definitionClass The class of the compiled definition
     * @param <T>             The bean type
     * @return An {@link Optional} of the definition, empty when no enabled definition was compiled as that class
     * @since 5.2.0
     */
    @SuppressWarnings("unchecked")
    default <T> Optional<BeanDefinition<T>> findBeanDefinitionByDefinitionClass(Class<? extends BeanDefinition<T>> definitionClass) {
        Objects.requireNonNull(definitionClass, "Definition class cannot be null");
        String definitionName = definitionClass.getName();
        BeanContext context = this instanceof BeanContext beanContext ? beanContext : null;
        for (BeanDefinitionReference<Object> reference : getBeanDefinitionReferences()) {
            if (!definitionName.equals(reference.getBeanDefinitionName())) {
                continue;
            }
            if (context == null) {
                BeanDefinition<Object> definition = reference.load();
                if (definition != null && definition.getClass() == definitionClass) {
                    return Optional.of((BeanDefinition<T>) definition);
                }
            } else if (reference.isEnabled(context)) {
                BeanDefinition<Object> definition = reference.load(context);
                if (definition != null && definition.getClass() == definitionClass && definition.isEnabled(context)) {
                    return Optional.of((BeanDefinition<T>) definition);
                }
            }
        }
        return Optional.empty();
    }

    /**
     * Obtain the proxy {@link BeanDefinition} for the bean of type and qualifier.
     *
     * @param beanType  The type
     * @param qualifier The qualifier
     * @param <T>       The concrete type
     * @return An {@link Optional} of the bean definition
     * @throws io.micronaut.context.exceptions.NonUniqueBeanException When multiple possible bean definitions exist
     *                                                                for the given type
     */
    default <T> Optional<BeanDefinition<T>> findProxyBeanDefinition(Class<T> beanType, @Nullable Qualifier<T> qualifier) {
        return findProxyBeanDefinition(Argument.of(beanType), qualifier);
    }

    /**
     * Obtain the proxy {@link BeanDefinition} for the bean of type and qualifier.
     *
     * @param beanType  The type
     * @param qualifier The qualifier
     * @param <T>       The concrete type
     * @return An {@link Optional} of the bean definition
     * @throws io.micronaut.context.exceptions.NonUniqueBeanException When multiple possible bean definitions exist
     *                                                                for the given type
     */
    <T> Optional<BeanDefinition<T>> findProxyBeanDefinition(Argument<T> beanType, @Nullable Qualifier<T> qualifier);

    /**
     * <p>Registers a new singleton bean at runtime. This method expects that the bean definition data will have been
     * compiled ahead of time.</p>
     *
     * <p>If bean definition data is found the method will perform dependency injection on the instance followed by
     * invoking any {@link jakarta.annotation.PostConstruct} hooks.</p>
     *
     * <p>If no bean definition data is found the bean is registered as is.</p>
     *
     * @param type      The bean type
     * @param singleton The singleton bean
     * @param qualifier The bean qualifier
     * @param <T>       The concrete type
     * @return This bean context
     * @deprecated Use {@link #registerBeanDefinition(RuntimeBeanDefinition)}
     */
    @Deprecated(forRemoval = true, since = "5.0")
    default <T> BeanDefinitionRegistry registerSingleton(Class<T> type, T singleton, @Nullable Qualifier<T> qualifier) {
        return registerSingleton(type, singleton, qualifier, true);
    }

    /**
     * <p>Registers a new singleton bean at runtime. This method expects that the bean definition data will have been
     * compiled ahead of time.</p>
     *
     * <p>If bean definition data is found the method will perform dependency injection on the instance followed by
     * invoking any {@link jakarta.annotation.PostConstruct} hooks.</p>
     *
     * <p>If no bean definition data is found the bean is registered as is.</p>
     *
     * @param type      the bean type
     * @param singleton The singleton bean
     * @param <T>       The concrete type
     * @return This bean context
     * @deprecated Use {@link #registerBeanDefinition(RuntimeBeanDefinition)}
     */
    @Deprecated(forRemoval = true, since = "5.0")
    default <T> BeanDefinitionRegistry registerSingleton(Class<T> type, T singleton) {
        return registerSingleton(type, singleton, null);
    }

    /**
     * <p>Registers a new singleton bean at runtime. This method expects that the bean definition data will have been
     * compiled ahead of time.</p>
     *
     * <p>If bean definition data is found the method will perform dependency injection on the instance followed by
     * invoking any {@link jakarta.annotation.PostConstruct} hooks.</p>
     *
     * <p>If no bean definition data is found the bean is registered as is.</p>
     *
     * @param singleton The singleton bean
     * @return This bean context
     * @deprecated Use {@link #registerBeanDefinition(RuntimeBeanDefinition)}
     */
    @Deprecated(forRemoval = true, since = "5.0")
    default BeanDefinitionRegistry registerSingleton(Object singleton) {
        ArgumentUtils.requireNonNull("singleton", singleton);
        Class type = singleton.getClass();
        return registerSingleton(type, singleton);
    }

    /**
     * <p>Registers a new singleton bean at runtime. This method expects that the bean definition data will have been
     * compiled ahead of time.</p>
     *
     * <p>If bean definition data is found and {@code inject} is {@code true}, the method will perform dependency
     * injection on the instance followed by invoking any {@link jakarta.annotation.PostConstruct} hooks. If
     * {@code inject} is {@code false}, both are skipped.</p>
     *
     * <p>If no bean definition data is found the bean is registered as is.</p>
     *
     * @param singleton The singleton bean
     * @param inject    Whether the singleton should be injected (defaults to true)
     * @return This bean context
     * @deprecated Use {@link #registerBeanDefinition(RuntimeBeanDefinition)}
     */
    @Deprecated(forRemoval = true, since = "5.0")
    default BeanDefinitionRegistry registerSingleton(Object singleton, boolean inject) {
        ArgumentUtils.requireNonNull("singleton", singleton);
        Class type = singleton.getClass();
        return registerSingleton(
            type,
            singleton,
            null,
            inject
        );
    }

    /**
     * Obtain a {@link BeanDefinition} for the given type.
     *
     * @param beanType  The type
     * @param qualifier The qualifier
     * @param <T>       The concrete type
     * @return The {@link BeanDefinition}
     * @throws io.micronaut.context.exceptions.NonUniqueBeanException When multiple possible bean definitions exist
     *                                                                for the given type
     * @throws NoSuchBeanException                                    If the bean cannot be found
     */
    default <T> BeanDefinition<T> getBeanDefinition(Class<T> beanType, @Nullable Qualifier<T> qualifier) {
        return findBeanDefinition(beanType, qualifier).orElseThrow(() -> new NoSuchBeanException(beanType, qualifier));
    }

    /**
     * Obtain a {@link BeanDefinition} for the given type.
     *
     * @param beanType  The potentially parameterized type
     * @param qualifier The qualifier
     * @param <T>       The concrete type
     * @return The {@link BeanDefinition}
     * @throws io.micronaut.context.exceptions.NonUniqueBeanException When multiple possible bean definitions exist
     *                                                                for the given type
     * @throws NoSuchBeanException                                    If the bean cannot be found
     * @since 3.0.
     */
    default <T> BeanDefinition<T> getBeanDefinition(Argument<T> beanType, @Nullable Qualifier<T> qualifier) {
        return findBeanDefinition(beanType, qualifier).orElseThrow(() -> new NoSuchBeanException(beanType, qualifier));
    }

    /**
     * Obtain the original {@link BeanDefinition} for a {@link io.micronaut.inject.ProxyBeanDefinition}.
     *
     * @param beanType  The type
     * @param qualifier The qualifier
     * @param <T>       The concrete type
     * @return The {@link BeanDefinition}
     * @throws io.micronaut.context.exceptions.NonUniqueBeanException When multiple possible bean definitions exist
     *                                                                for the given type
     * @throws NoSuchBeanException                                    If the bean cannot be found
     */
    default <T> BeanDefinition<T> getProxyTargetBeanDefinition(Class<T> beanType, @Nullable Qualifier<T> qualifier) {
        return findProxyTargetBeanDefinition(beanType, qualifier).orElseThrow(() -> new NoSuchBeanException(beanType, qualifier));
    }

    /**
     * Obtain the original {@link BeanDefinition} for a {@link io.micronaut.inject.ProxyBeanDefinition}.
     *
     * @param beanType  The type
     * @param qualifier The qualifier
     * @param <T>       The concrete type
     * @return The {@link BeanDefinition}
     * @throws io.micronaut.context.exceptions.NonUniqueBeanException When multiple possible bean definitions exist
     *                                                                for the given type
     * @throws NoSuchBeanException                                    If the bean cannot be found
     * @since 3.0.0
     */
    default <T> BeanDefinition<T> getProxyTargetBeanDefinition(Argument<T> beanType, @Nullable Qualifier<T> qualifier) {
        return findProxyTargetBeanDefinition(beanType, qualifier).orElseThrow(() -> new NoSuchBeanException(beanType, qualifier));
    }

    /**
     * Obtain a {@link BeanDefinition} for the given type.
     *
     * @param beanType The type
     * @param <T>      The concrete type
     * @return The {@link BeanDefinition}
     * @throws io.micronaut.context.exceptions.NonUniqueBeanException When multiple possible bean definitions exist
     *                                                                for the given type
     * @throws NoSuchBeanException                                    If the bean cannot be found
     */
    default <T> BeanDefinition<T> getBeanDefinition(Class<T> beanType) {
        return findBeanDefinition(beanType, null).orElseThrow(() -> new NoSuchBeanException(beanType));
    }

    /**
     * Obtain a {@link BeanDefinition} for the given type.
     *
     * @param beanType The type
     * @param <T>      The concrete type
     * @return The {@link BeanDefinition}
     * @throws io.micronaut.context.exceptions.NonUniqueBeanException When multiple possible bean definitions exist
     *                                                                for the given type
     * @throws NoSuchBeanException                                    If the bean cannot be found
     * @since 3.0.0
     */
    default <T> BeanDefinition<T> getBeanDefinition(Argument<T> beanType) {
        return getBeanDefinition(beanType, null);
    }

    /**
     * Obtain a {@link BeanDefinition} for the given type.
     *
     * @param beanType The type
     * @param <T>      The concrete type
     * @return An {@link Optional} of the bean definition
     * @throws io.micronaut.context.exceptions.NonUniqueBeanException When multiple possible bean definitions exist
     *                                                                for the given type
     */
    default <T> Optional<BeanDefinition<T>> findBeanDefinition(Class<T> beanType) {
        return findBeanDefinition(beanType, null);
    }

    /**
     * Return whether the bean of the given type is contained within this context.
     *
     * @param beanType The bean type
     * @return True if it is
     */
    @SuppressWarnings("ConstantConditions")
    default boolean containsBean(Class<?> beanType) {
        return beanType != null && containsBean(beanType, null);
    }
}

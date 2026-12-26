/*
 * Copyright 2017-2024 original authors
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
package io.micronaut.inject.qualifiers;

import io.micronaut.context.Qualifier;
import io.micronaut.core.annotation.Internal;
import io.micronaut.inject.BeanDefinition;
import io.micronaut.inject.BeanType;
import io.micronaut.inject.QualifiedBeanType;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * Qualifies the origin bean definition that was used to create an each bean, or for another type the beans derived from
 * that origin. It chooses among all the candidates, so it is not a {@link FilteringQualifier}.
 *
 * @param <T> The type
 * @author Denis Stepanov
 * @since 4.6
 */
@Internal
public final class EachBeanQualifier<T> implements Qualifier<T> {

    private final BeanDefinition<?> beanDefinition;

    public EachBeanQualifier(BeanDefinition<?> beanDefinition) {
        this.beanDefinition = beanDefinition;
    }

    public BeanDefinition<?> getBeanDefinition() {
        return beanDefinition;
    }

    @Override
    public boolean doesQualify(Class<T> beanType, BeanType<T> candidate) {
        return candidate.equals(beanDefinition) || isDerived(candidate);
    }

    @Override
    public boolean doesQualify(Class<T> beanType, QualifiedBeanType<T> candidate) {
        return doesQualify(beanType, (BeanType<T>) candidate);
    }

    @Override
    public <BT extends BeanType<T>> Stream<BT> reduce(Class<T> beanType, Stream<BT> candidates) {
        return select(candidates.toList()).stream();
    }

    @Override
    public <BT extends BeanType<T>> Collection<BT> filter(Class<T> beanType, Collection<BT> candidates) {
        return select(candidates);
    }

    @Override
    public <BT extends QualifiedBeanType<T>> Collection<BT> filterQualified(Class<T> beanType, Collection<BT> candidates) {
        return select(candidates);
    }

    /**
     * Whether the qualifier chooses an origin among candidates of different bean types, as this qualifier and
     * {@link EachBeanPrimaryQualifier} do, also as a part of a composite. Any other qualifier looks at the candidates of
     * one bean type at most, as the one for the closest type arguments does to compare them.
     *
     * @param qualifier The qualifier
     * @return Whether it selects an origin across bean types, so it has to be given the candidates of all of them
     * @since 5.3.4
     */
    public static boolean choosesOrigin(Qualifier<?> qualifier) {
        if (qualifier instanceof CompositeQualifier<?> composite) {
            for (Qualifier<?> part : composite.getQualifiers()) {
                if (choosesOrigin(part)) {
                    return true;
                }
            }
            return false;
        }
        return qualifier instanceof EachBeanQualifier<?> || qualifier instanceof EachBeanPrimaryQualifier<?>;
    }

    /**
     * Filters candidates of different types. The parts of a composite apply in their order: one that chooses an origin
     * to all the candidates left, and any other to those of each type, as beans of that type.
     *
     * @param qualifier  The qualifier
     * @param candidates The candidates
     * @param <BT>       The bean type
     * @return The candidates that qualify
     * @since 5.3.4
     */
    public static <BT extends QualifiedBeanType<Object>> Collection<BT> filterByOwnType(Qualifier<Object> qualifier, Collection<BT> candidates) {
        if (!choosesOrigin(qualifier)) {
            // together for each type, as a qualifier can compare the candidates to find the closest one
            Map<Class<Object>, List<BT>> candidatesByType = new LinkedHashMap<>();
            for (BT candidate : candidates) {
                candidatesByType.computeIfAbsent(candidate.getBeanType(), type -> new ArrayList<>()).add(candidate);
            }
            List<BT> filtered = new ArrayList<>(candidates.size());
            candidatesByType.forEach((type, ofType) -> filtered.addAll(qualifier.filterQualified(type, ofType)));
            return filtered;
        }
        if (qualifier instanceof CompositeQualifier<Object> composite) {
            Collection<BT> filtered = candidates;
            for (Qualifier<Object> part : composite.getQualifiers()) {
                filtered = filterByOwnType(part, filtered);
            }
            return filtered;
        }
        return qualifier.filterQualified(Object.class, candidates);
    }

    /**
     * Selects the origin bean, or the beans derived from it when it is not among the candidates.
     */
    private <BT extends BeanType<T>> Collection<BT> select(Collection<BT> candidates) {
        List<BT> derived = new ArrayList<>(candidates.size());
        for (BT candidate : candidates) {
            if (candidate.equals(beanDefinition)) {
                return List.of(candidate);
            }
            if (isDerived(candidate)) {
                derived.add(candidate);
            }
        }
        return derived;
    }

    /**
     * Whether the candidate is derived from the origin bean, directly or through another
     * {@link io.micronaut.context.annotation.EachBean @EachBean}, which hands its qualifier on.
     */
    private boolean isDerived(BeanType<T> candidate) {
        Qualifier<T> declaredQualifier = candidate instanceof QualifiedBeanType<T> qualified ? qualified.getDeclaredQualifier() : null;
        return declaredQualifier != null
            && !declaredQualifier.contains(Qualifiers.any()) // contains every qualifier, but is not derived
            && declaredQualifier.contains(this);
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (o == null || !EachBeanQualifier.class.isAssignableFrom(o.getClass())) {
            return false;
        }

        EachBeanQualifier<?> that = (EachBeanQualifier<?>) o;

        return beanDefinition.equals(that.beanDefinition);
    }

    @Override
    public String toString() {
        return "EachBeanQualifier('" + beanDefinition + "')";
    }

    @Override
    public int hashCode() {
        return beanDefinition.hashCode();
    }

}

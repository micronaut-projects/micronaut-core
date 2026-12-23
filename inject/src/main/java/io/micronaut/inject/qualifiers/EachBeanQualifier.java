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
import java.util.List;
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
     * Applies the choice of an origin to candidates that a qualifier accepted one by one. This qualifier and
     * {@link EachBeanPrimaryQualifier}, also as a part of a composite, choose among all the candidates. Any other
     * qualifier decides on each candidate alone, so it keeps them all.
     *
     * @param qualifier  The qualifier that accepted the candidates
     * @param candidates The candidates
     * @param <T>        The type
     * @param <BT>       The bean type subclass
     * @return The candidates of the origin
     * @since 5.3.4
     */
    public static <T, BT extends BeanType<T>> Collection<BT> selectOrigin(Qualifier<T> qualifier, Collection<BT> candidates) {
        if (qualifier instanceof EachBeanQualifier<T> origin) {
            return origin.select(candidates);
        }
        if (qualifier instanceof EachBeanPrimaryQualifier<T> primaryOrigin) {
            return primaryOrigin.preferOrigin(candidates);
        }
        Collection<BT> selected = candidates;
        if (qualifier instanceof CompositeQualifier<T> composite) {
            for (Qualifier<T> part : composite.getQualifiers()) {
                selected = selectOrigin(part, selected);
            }
        }
        return selected;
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

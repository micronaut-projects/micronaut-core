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

import io.micronaut.core.annotation.Experimental;
import io.micronaut.core.beans.exceptions.IntrospectionException;
import io.micronaut.core.util.ArgumentUtils;
import java.lang.annotation.Annotation;
import java.util.Collection;
import java.util.Collections;
import java.util.Iterator;
import java.util.Optional;
import java.util.function.Predicate;

/**
 * Primary interface for obtaining {@link BeanIntrospection} instances that are computed at compilation time.
 *
 * @author graemerocher
 * @since 1.0
 * @see io.micronaut.core.annotation.Introspected
 * @see BeanIntrospection
 */
//@Immutable
public interface BeanIntrospector {

    /**
     * The default shared {@link BeanIntrospector}.
     */
    // The package-private DefaultBeanIntrospector is only instantiated by this interface, so no other thread can initialize it first
    @SuppressWarnings("ClassInitializationDeadlock")
    BeanIntrospector SHARED = new DefaultBeanIntrospector();

    /**
     * Creates a new default bean introspector that uses the given
     * classloader.
     *
     * @since 3.0.1
     * @param classLoader The class loader to load introspections
     * @return A new bean introspector
     */
    static BeanIntrospector forClassLoader(ClassLoader classLoader) {
        return new DefaultBeanIntrospector(classLoader);
    }

    /**
     * Finds introspections with the given filter.
     * @param filter A filter that receives a {@link BeanIntrospectionReference}
     * @return A collection of introspections
     */
    Collection<BeanIntrospection<Object>> findIntrospections(Predicate<? super BeanIntrospectionReference<?>> filter);

    /**
     * Finds introspections with the given filter.
     * @param filter A filter that receives a {@link BeanIntrospectionReference}
     * @return A collection of introspections
     * @since 3.0
     */
    Collection<Class<?>> findIntrospectedTypes(Predicate<? super BeanIntrospectionReference<?>> filter);

    /**
     * Finds the introspected type of the given name among the generated introspections, without
     * {@link Class#forName(String)}: the type is loaded by the reference of its introspection. A fallback is
     * never asked.
     *
     * @param name The binary name of the type, as {@link Class#getName()} reports it
     * @return The type, empty when no generated introspection describes it
     * @since 5.3.0
     */
    default Optional<Class<?>> findIntrospectedType(String name) {
        ArgumentUtils.requireNonNull("name", name);
        Iterator<Class<?>> iterator = findIntrospectedTypes(reference -> reference.getName().equals(name)).iterator();
        return iterator.hasNext() ? Optional.of(iterator.next()) : Optional.empty();
    }

    /**
     * Find a {@link BeanIntrospection} for the given bean type.
     *
     * @param beanType The bean type
     * @param <T> The bean generic type
     * @return An optional introspection
     */
 <T> Optional<BeanIntrospection<T>> findIntrospection(Class<T> beanType);

    /**
     * Finds introspections for classes annotated with the given stereotype.
     *
     * @param stereotype The stereotype
     * @return The introspections
     */
    default Collection<BeanIntrospection<Object>> findIntrospections(Class<? extends Annotation> stereotype) {
        ArgumentUtils.requireNonNull("stereotype", stereotype);
        return findIntrospections(ref -> ref.getAnnotationMetadata().hasStereotype(stereotype));
    }

    /**
     * Finds introspections for classes annotated with the given stereotype.
     *
     * @param stereotype The stereotype
     * @param packageNames The package names to include in the search
     * @return The introspections
     */
    default Collection<BeanIntrospection<Object>> findIntrospections(Class<? extends Annotation> stereotype, String... packageNames) {
        ArgumentUtils.requireNonNull("stereotype", stereotype);
        ArgumentUtils.requireNonNull("packageNames", packageNames);
        if (packageNames.length == 0) {
            return Collections.emptyList();
        }
        String[] prefixes = new String[packageNames.length];
        for (int i = 0; i < packageNames.length; i++) {
            prefixes[i] = packageNames[i] + ".";
        }
        return findIntrospections(ref -> {
            String name = ref.getName();
            for (String prefix : prefixes) {
                if (name.startsWith(prefix)) {
                    return ref.getAnnotationMetadata().hasStereotype(stereotype);
                }
            }
            return false;
        });
    }

    /**
     * Retrieves an introspection for the given type.
     * @param beanType The bean type
     * @param <T> The bean generic type
     * @return The introspection
     * @throws IntrospectionException If no introspection data is found and the bean is not annotated with {@link io.micronaut.core.annotation.Introspected}
     */
    default <T> BeanIntrospection<T> getIntrospection(Class<T> beanType) {
        return findIntrospection(beanType).orElseThrow(() -> new IntrospectionException("No bean introspection available for type [" + beanType + "]. Ensure the class is annotated with io.micronaut.core.annotation.Introspected"));
    }

    /**
     * This introspector without its fallbacks: a view that answers only with the introspections generated at
     * compile time, even when a {@link BeanIntrospectionFallback}, such as the one of {@code micronaut-reflection},
     * is on the class path. {@link #findIntrospections(Predicate)} and {@link #findIntrospectedTypes(Predicate)}
     * never ask a fallback, so they answer as this introspector does.
     *
     * <p>An introspector that has no fallbacks returns itself.</p>
     *
     * @return The introspector of the generated introspections only
     * @since 5.3.0
     */
    @Experimental
    default BeanIntrospector withoutFallbacks() {
        return this;
    }
}

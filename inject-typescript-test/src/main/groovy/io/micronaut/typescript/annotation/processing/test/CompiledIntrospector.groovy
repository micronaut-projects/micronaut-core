/*
 * Copyright 2017-2026 original authors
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
package io.micronaut.typescript.annotation.processing.test

import io.micronaut.core.beans.BeanIntrospection
import io.micronaut.core.beans.BeanIntrospectionReference
import io.micronaut.core.beans.BeanIntrospector

import java.util.function.Predicate

/**
 * Finds the introspections a compilation in memory wrote. An application finds its introspections by the entries
 * the build wrote to the class path, which a class loader over the compiled classes of a specification cannot list,
 * so the introspections are found here by the names of the classes instead. Anything else is left to the class path.
 */
class CompiledIntrospector implements BeanIntrospector {

    private final ClassLoader classLoader
    private final Object lock = new Object()
    private List<BeanIntrospectionReference> references

    /**
     * @param classLoader The class loader of the compiled classes
     */
    CompiledIntrospector(ClassLoader classLoader) {
        this.classLoader = classLoader
    }

    private List<BeanIntrospectionReference> references() {
        synchronized (lock) {
            if (references == null) {
                List<String> names = classLoader.respondsTo("getClassNames") ? classLoader.classNames : []
                references = names.findAll { it.endsWith('$Introspection') }
                    .collect { (BeanIntrospectionReference) classLoader.loadClass(it).getDeclaredConstructor().newInstance() }
            }
            return references
        }
    }

    @Override
    Collection<BeanIntrospection<Object>> findIntrospections(Predicate<? super BeanIntrospectionReference<?>> filter) {
        List<BeanIntrospection<Object>> found = references().findAll { filter.test(it) }.collect { it.load() }
        found.addAll(SHARED.findIntrospections(filter))
        return found
    }

    @Override
    Collection<Class<?>> findIntrospectedTypes(Predicate<? super BeanIntrospectionReference<?>> filter) {
        List<Class<?>> found = references().findAll { filter.test(it) }.collect { it.beanType }
        found.addAll(SHARED.findIntrospectedTypes(filter))
        return found
    }

    @Override
    <T> Optional<BeanIntrospection<T>> findIntrospection(Class<T> beanType) {
        BeanIntrospectionReference reference = references().find { it.beanType == beanType }
        return reference != null ? Optional.of((BeanIntrospection<T>) reference.load()) : SHARED.findIntrospection(beanType)
    }
}

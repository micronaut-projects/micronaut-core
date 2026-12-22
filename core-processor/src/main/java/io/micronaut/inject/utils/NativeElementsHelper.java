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
package io.micronaut.inject.utils;

import io.micronaut.core.annotation.Internal;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The native elements helper.
 *
 * @param <C> The class native element type
 * @param <M> The method native element type
 * @author Denis Stepanov
 * @since 4.3.0
 */
@Internal
public abstract class NativeElementsHelper<C, M> {

    private final Set<Object> processedClasses = new HashSet<>();
    private final Map<MethodCacheKey, Collection<M>> overridesCache = new HashMap<>();

    /**
     * @param nativeClassType The native class type to cleanup
     */
    public void cleanupForClass(Object nativeClassType) {
        processedClasses.remove(nativeClassType);
        overridesCache.entrySet().removeIf(e -> e.getKey().classKey.equals(nativeClassType));
    }

    /**
     * Forgets everything computed so far, for when the native elements it was computed from are no longer valid,
     * such as a new round of a compiler that creates new elements every round.
     *
     * @since 5.3.0
     */
    protected void clearCaches() {
        processedClasses.clear();
        overridesCache.clear();
    }

    /**
     * Check if one method overrides another.
     *
     * @param m1    The override method
     * @param m2    The overridden method
     * @param owner The class owner of the methods
     * @return true if overridden
     */
    protected abstract boolean overrides(M m1, M m2, C owner);

    /**
     * Gets the element name.
     *
     * @param element The element
     * @return The name
     */
    protected abstract String getMethodName(M element);

    /**
     * Extracts the super class.
     *
     * @param classNode The class
     * @return The super calss
     */
    @Nullable
    protected abstract C getSuperClass(C classNode);

    /**
     * Extracts the interfaces of the class.
     *
     * @param classNode The class
     * @return The interfaces
     */
    protected abstract Collection<C> getInterfaces(C classNode);

    /**
     * Extracts the enclosed elements of the class.
     *
     * @param classNode The class
     * @return The enclosed elements
     */
    protected abstract List<M> getMethods(C classNode);

    /**
     * Checks if the class needs to be excluded.
     *
     * @param classNode The class
     * @return true if to exclude
     */
    protected abstract boolean excludeClass(C classNode);

    /**
     * Is interface.
     *
     * @param classNode The class node
     * @return true if interface
     */
    protected abstract boolean isInterface(C classNode);

    /**
     * Get a class cache key.
     *
     * @param classElement The class element
     * @return a new key or the previous value
     */
    protected Object getClassCacheKey(C classElement) {
        return classElement;
    }

    /**
     * Get a method cache key.
     *
     * @param methodElement The method element
     * @return a new key or the previous value
     */
    protected Object getMethodCacheKey(M methodElement) {
        return methodElement;
    }

    /**
     * Populate with the class hierarchy.
     *
     * @param element   The element
     * @param hierarchy The hierarchy
     */
    public final void populateTypeHierarchy(C element, List<C> hierarchy) {
        for (C anInterface : getInterfaces(element)) {
            populateTypeHierarchy(anInterface, hierarchy);
        }
        C superClass = getSuperClass(element);
        if (superClass != null) {
            populateTypeHierarchy(superClass, hierarchy);
        }
        if (!excludeClass(element)) {
            hierarchy.add(element);
        }
    }

    /**
     * Find overridden methods.
     *
     * @param classNode     The class of the method
     * @param methodElement The method
     * @return the overridden methods
     */
    public final Collection<M> findOverriddenMethods(C classNode, M methodElement) {
        Object classCacheKey = getClassCacheKey(classNode);
        MethodCacheKey methodCacheKey = new MethodCacheKey(
            classCacheKey,
            getMethodCacheKey(methodElement)
        );
        Collection<M> overriddenMethods = overridesCache.get(methodCacheKey);
        if (overriddenMethods != null) {
            return overriddenMethods;
        }
        if (processedClasses.contains(classCacheKey)) {
            return List.of();
        }
        if (!isInterface(classNode)) {
            C superClass = getSuperClass(classNode);
            if ((superClass == null || excludeClass(superClass)) && getInterfaces(classNode).isEmpty()) {
                processedClasses.add(classCacheKey);
                return List.of();
            }
        }
        Map<String, List<MethodElement<M>>> allElements = getAllElements(classNode);
        for (List<MethodElement<M>> sameNameMethods : allElements.values()) {
            for (MethodElement<M> method : sameNameMethods) {
                if (method.overridden.isEmpty()) {
                    continue;
                }
                overridesCache.put(
                    new MethodCacheKey(
                        classCacheKey,
                        getMethodCacheKey(method.methodElement)
                    ),
                    method.overridden
                );
            }
        }
        processedClasses.add(classCacheKey);
        return overridesCache.getOrDefault(methodCacheKey, List.of());
    }

    private Map<String, List<MethodElement<M>>> getAllElements(C classNode) {
        Map<String, List<MethodElement<M>>> elementsByName = new HashMap<>();
        List<MethodElement<M>> cache = new ArrayList<>(20);
        if (isInterface(classNode)) {
            processInterfaceHierarchy(classNode, classNode, cache, elementsByName, true);
        } else {
            processClassHierarchy(classNode, classNode, cache, elementsByName, true);
        }
        return elementsByName;
    }

    private void processClassHierarchy(C owner,
                                       C classNode,
                                       List<MethodElement<M>> cache,
                                       Map<String, List<MethodElement<M>>> collectedMethodsByName,
                                       boolean includeAbstract) {
        if (excludeClass(classNode)) {
            return;
        }
        C superClass = getSuperClass(classNode);
        if (superClass != null) {
            processClassHierarchy(owner, superClass, cache, collectedMethodsByName, includeAbstract);
        }
        reduce(owner, collectedMethodsByName, getMethods(classNode), cache, false, false);
        for (C anInterface : getInterfaces(classNode)) {
            processInterfaceHierarchy(owner, anInterface, cache, collectedMethodsByName, includeAbstract);
        }
    }

    private void processInterfaceHierarchy(C owner,
                                           C classNode,
                                           List<MethodElement<M>> cache,
                                           Map<String, List<MethodElement<M>>> collectedMethodsByName,
                                           boolean includeAbstract) {
        if (excludeClass(classNode)) {
            return;
        }
        for (C anInterface : getInterfaces(classNode)) {
            processInterfaceHierarchy(owner, anInterface, cache, collectedMethodsByName, includeAbstract);
        }
        reduce(owner, collectedMethodsByName, getMethods(classNode), cache, true, includeAbstract);
    }

    private void reduce(C owner,
                        Map<String, List<MethodElement<M>>> collectedMethodsByName,
                        List<M> newMethodElements,
                        List<MethodElement<M>> cache,
                        boolean isInterface,
                        boolean includesAbstract) {
        cache.clear(); // Reusing this collection for all the calls
        classElements:
        for (M newElement : newMethodElements) {
            String methodName = getMethodName(newElement);
            List<MethodElement<M>> sameNameMethods = collectedMethodsByName.get(methodName);
            if (sameNameMethods != null) {
                for (Iterator<MethodElement<M>> iterator = sameNameMethods.iterator(); iterator.hasNext(); ) {
                    MethodElement<M> existingEntry = iterator.next();
                    M existingElement = existingEntry.methodElement;
                    LinkedHashSet<M> overridden = existingEntry.overridden;
                    if (isInterface) {
                        if (existingElement == newElement) {
                            continue classElements;
                        }
                        if (overrides(existingElement, newElement, owner)) {
                            overridden.add(newElement);
                            continue classElements;
                        } else if (includesAbstract && overrides(newElement, existingElement, owner)) {
                            iterator.remove();
                            overridden.add(existingElement);
                            cache.add(new MethodElement<>(newElement, overridden));
                            continue classElements;
                        }
                    } else if (overrides(newElement, existingElement, owner)) {
                        iterator.remove();
                        overridden.add(existingElement);
                        cache.add(new MethodElement<>(newElement, overridden));
                        continue classElements;
                    }
                }
            }
            cache.add(new MethodElement<>(newElement, new LinkedHashSet<>()));
        }
        for (MethodElement<M> entry : cache) {
            collectedMethodsByName.computeIfAbsent(getMethodName(entry.methodElement), k -> new ArrayList<>(2)).add(entry);
        }
    }

    /**
     * The method element.
     *
     * @param methodElement The element
     * @param overridden    The overridden collection
     * @param <N>           The native method element type
     */
    public record MethodElement<N>(N methodElement, LinkedHashSet<N> overridden) {
    }

    private record MethodCacheKey(Object classKey, Object methodKey) {
    }

}

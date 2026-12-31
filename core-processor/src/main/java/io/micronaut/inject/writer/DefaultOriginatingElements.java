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
package io.micronaut.inject.writer;

import io.micronaut.core.annotation.Internal;
import io.micronaut.core.util.CollectionUtils;
import io.micronaut.inject.ast.Element;
import io.micronaut.inject.ast.MemberElement;
import io.micronaut.inject.ast.ParameterElement;

import java.util.Map;
import java.util.Objects;

/**
 * Default implementation of the {@link OriginatingElements} interface.
 *
 * @author graemerocher
 * @since 2.1.1
 */
@Internal
final class DefaultOriginatingElements implements OriginatingElements {
    private final Map<Object, Element> originatingElements;

    /**
     * Default constructor.
     * @param originatingElements The elements
     */
    DefaultOriginatingElements(Element... originatingElements) {
        this.originatingElements = CollectionUtils.newLinkedHashMap(originatingElements != null ? originatingElements.length : 5);
        if (originatingElements != null) {
            for (Element originatingElement : originatingElements) {
                if (originatingElement != null) {
                    addOriginatingElement(originatingElement);
                }
            }
        }
    }

    @Override
    public void addOriginatingElement(Element element) {
        Objects.requireNonNull(element, "Element cannot be null");
        this.originatingElements.put(
                key(element),
                element
        );
    }

    @Override
    public Element[] getOriginatingElements() {
        return this.originatingElements.values().toArray(Element.EMPTY_ELEMENT_ARRAY);
    }

    /**
     * A member is identified with its declaring type, since members of several types may have the same name. So may
     * parameters, and not every parameter provides its method, so a parameter is identified by the element itself.
     */
    private static Object key(Element element) {
        if (element instanceof ParameterElement) {
            return element;
        }
        return element instanceof MemberElement memberElement ? memberElement.getDeclaringType().getName() + '#' + element.getName() : element.getName();
    }
}

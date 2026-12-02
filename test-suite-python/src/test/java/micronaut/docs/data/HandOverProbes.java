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
package micronaut.docs.data;

import io.micronaut.core.beans.BeanIntrospection;

import java.util.Collection;

/**
 * Changes made by Java to the wrapper of a Python object, for the hand-over tests.
 */
public final class HandOverProbes {
    private HandOverProbes() {
    }

    /**
     * Appends an element to the collection a property of a wrapper holds, in place.
     *
     * @param wrapper The wrapper
     * @param property The property
     * @param element The element
     */
    @SuppressWarnings("unchecked")
    public static void append(Object wrapper, String property, Object element) {
        BeanIntrospection<Object> introspection = BeanIntrospection.getIntrospection((Class<Object>) wrapper.getClass());
        Collection<Object> collection = (Collection<Object>) introspection.getRequiredProperty(property, Object.class).get(wrapper);
        collection.add(element);
    }
}

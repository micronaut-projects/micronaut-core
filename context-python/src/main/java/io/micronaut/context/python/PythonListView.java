/*
 * Copyright 2017-2025 original authors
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
package io.micronaut.context.python;

import io.micronaut.core.annotation.Internal;
import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.Value;
import org.jspecify.annotations.Nullable;

import java.io.Serial;
import java.io.Serializable;
import java.util.AbstractList;
import java.util.ArrayList;
import java.util.RandomAccess;

/**
 * The Java view of a Python {@code list} attribute: element reads convert the Python element to the
 * declared element type, element writes convert the Java value for the Python context. Serialization
 * writes a plain {@link ArrayList} copy of the elements.
 *
 * @param <E> The element type
 * @since 5.2.0
 */
@Internal
@SuppressWarnings("java:S2160") // AbstractList provides value-based equality over this view's elements.
final class PythonListView<E> extends AbstractList<E> implements PythonCollectionView, RandomAccess, Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    private final transient Value list;
    private final transient Class<E> elementType;

    PythonListView(Value list, Class<E> elementType) {
        this.list = list;
        this.elementType = elementType;
    }

    @Override
    public Value pythonValue() {
        return list;
    }

    @Override
    public @Nullable E get(int index) {
        return PythonContextRegistry.withExecutionFrameOrNull(list.getContext(), () ->
            PythonCoercion.viewElement(list.getArrayElement(index), elementType));
    }

    @Override
    public @Nullable E set(int index, @Nullable E element) {
        Context context = list.getContext();
        return PythonContextRegistry.withExecutionFrameOrNull(context, () -> {
            E previous = PythonCoercion.viewElement(list.getArrayElement(index), elementType);
            list.setArrayElement(index, pythonElement(element, context));
            return previous;
        });
    }

    @Override
    public boolean add(@Nullable E element) {
        Context context = list.getContext();
        PythonContextRegistry.runInExecutionFrame(context, () -> list.invokeMember("append", pythonElement(element, context)));
        return true;
    }

    @Override
    public void add(int index, @Nullable E element) {
        Context context = list.getContext();
        PythonContextRegistry.runInExecutionFrame(context, () -> {
            int size = (int) list.getArraySize();
            if (index < 0 || index > size) {
                throw new IndexOutOfBoundsException("Index: " + index + ", Size: " + size);
            }
            list.invokeMember("insert", index, pythonElement(element, context));
        });
    }

    @Override
    public @Nullable E remove(int index) {
        return PythonContextRegistry.withExecutionFrameOrNull(list.getContext(), () -> {
            int size = (int) list.getArraySize();
            if (index < 0 || index >= size) {
                throw new IndexOutOfBoundsException("Index: " + index + ", Size: " + size);
            }
            // converted first: an element the view cannot convert stays in the list
            E previous = PythonCoercion.viewElement(list.getArrayElement(index), elementType);
            list.invokeMember("pop", index);
            return previous;
        });
    }

    @Override
    public void clear() {
        PythonContextRegistry.runInExecutionFrame(list.getContext(), () -> list.invokeMember("clear"));
    }

    @Override
    public int size() {
        return PythonContextRegistry.withExecutionFrame(list.getContext(), () -> (int) list.getArraySize());
    }

    private static Object pythonElement(@Nullable Object element, Context context) {
        Object coerced = PythonCoercion.viewValue(element, context);
        return coerced == null ? PythonContextRuntime.none(context) : coerced;
    }

    @Serial
    private Object writeReplace() {
        return new ArrayList<>(this);
    }
}

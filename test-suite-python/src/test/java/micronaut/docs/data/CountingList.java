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

import java.util.AbstractList;

/**
 * A list of one element repeated, which counts the elements read from it and fails beyond a limit, so a
 * test measures how many elements an operation reads rather than exhausting the heap.
 */
public final class CountingList extends AbstractList<Object> {
    private final Object element;
    private final int size;
    private final int limit;
    private int reads;

    /**
     * @param element The element
     * @param size The size of the list
     * @param limit The number of reads beyond which a read fails
     */
    public CountingList(Object element, int size, int limit) {
        this.element = element;
        this.size = size;
        this.limit = limit;
    }

    @Override
    public Object get(int index) {
        if (++reads > limit) {
            throw new IllegalStateException("Read more than " + limit + " elements of a list of " + size);
        }
        return element;
    }

    @Override
    public int size() {
        return size;
    }

    /**
     * @return The number of elements read
     */
    public int getReads() {
        return reads;
    }
}

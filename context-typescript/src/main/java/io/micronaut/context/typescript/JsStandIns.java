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
package io.micronaut.context.typescript;

import io.micronaut.core.annotation.Internal;
import org.jspecify.annotations.Nullable;

import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Function;

/**
 * The copies a loop made of data that Java handed to JavaScript as it is, by the Java object, for as long as that
 * object is held elsewhere: the copy of each is made once, so that what is read twice is the same. A Java object is
 * known by its identity, and not by what it equals, which two distinct objects of data may. The copy is held
 * strongly and the Java object weakly: a copy refers to nothing of the Java object it was made from, and one that
 * would is not kept. Used on the loop's thread alone.
 */
@Internal
final class JsStandIns {

    private final ReferenceQueue<Object> collected = new ReferenceQueue<>();
    private final Map<Key, Object> copies = new HashMap<>();

    /**
     * @param java The Java object
     * @param copy Makes the copy of it
     * @return The copy made of the object before, or the one made now, which is kept where it is an object of
     *     JavaScript and not the Java object itself
     */
    @Nullable Object copyOf(Object java, Function<Object, @Nullable Object> copy) {
        forgetCollected();
        Object known = copies.get(new Key(java, null));
        if (known != null) {
            return known;
        }
        Object made = copy.apply(java);
        if (made != null && made != java && !(made instanceof org.graalvm.polyglot.Value value && value.isHostObject())) {
            copies.put(new Key(java, collected), made);
        }
        return made;
    }

    /**
     * @return How many copies are kept
     */
    int size() {
        forgetCollected();
        return copies.size();
    }

    private void forgetCollected() {
        // what the queue holds are the keys, which were made with it
        Key gone;
        while ((gone = (Key) collected.poll()) != null) {
            copies.remove(gone);
        }
    }

    // A Java object by its identity, held weakly
    private static final class Key extends WeakReference<Object> {
        private final int hash;

        Key(Object java, @Nullable ReferenceQueue<Object> queue) {
            super(java, queue);
            this.hash = System.identityHashCode(java);
        }

        @Override
        public int hashCode() {
            return hash;
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) {
                return true;
            }
            if (!(other instanceof Key key)) {
                return false;
            }
            Object java = get();
            return java != null && java == key.get();
        }
    }
}

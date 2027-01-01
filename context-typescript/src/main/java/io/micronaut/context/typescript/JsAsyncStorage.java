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
import io.micronaut.core.propagation.PropagatedContext;
import io.micronaut.core.propagation.PropagatedContextElement;
import org.graalvm.polyglot.Value;
import org.jspecify.annotations.Nullable;

/**
 * What the module {@code node:async_hooks} of the run time keeps a store in: the propagated context. An
 * {@code AsyncLocalStorage} runs a function with a store, and whatever the function calls or awaits finds it. Here
 * the store is an element of the propagated context of the call, so it is found wherever that context is: after
 * each {@code await} of a function the build compiled, see {@link JsPropagation}, in what the run time settles for
 * the call, and after a blocking call of Java.
 *
 * <p>A storage is an object of one event loop, and so is what it stores: each loop evaluates the module that
 * creates the storage, and has its own. The key of a storage is made for that object, so a call that another loop
 * carries on finds no store of this one there, which it could not read.</p>
 */
@Internal
final class JsAsyncStorage {

    private JsAsyncStorage() {
    }

    /**
     * @return What stands for one storage in the propagated context
     */
    static Object key() {
        return new Object();
    }

    /**
     * Runs a function with a store.
     *
     * @param key What stands for the storage
     * @param held What holds the store, an object of the context of the storage
     * @param function The function
     * @return What the function returned
     */
    static Value run(Value key, Value held, Value function) {
        return PropagatedContext.getOrEmpty().plus(new Stored(key.asHostObject(), held)).propagate(() -> function.execute());
    }

    /**
     * @param key What stands for a storage
     * @return What holds the store the calling thread has for the storage, or {@code null} if it has none
     */
    static @Nullable Value get(Value key) {
        Object storage = key.asHostObject();
        // the last that was added first: a store that is set inside another hides it
        return PropagatedContext.getOrEmpty().findAll(Stored.class)
            .filter(stored -> stored.storage() == storage)
            .findFirst()
            .map(Stored::held)
            .orElse(null);
    }

    /**
     * Runs a function with a propagated context that was kept, in place of that of the calling thread.
     *
     * @param kept What {@link JsPropagation#current()} answered: a context, or nothing
     * @param function The function
     * @return What the function returned
     */
    static Value runIn(Value kept, Value function) {
        PropagatedContext context = kept.isHostObject() ? kept.asHostObject() : PropagatedContext.empty();
        return context.propagate(() -> function.execute());
    }

    private record Stored(Object storage, Value held) implements PropagatedContextElement {
    }
}

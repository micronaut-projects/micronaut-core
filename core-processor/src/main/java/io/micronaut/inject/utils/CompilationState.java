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
package io.micronaut.inject.utils;

import io.micronaut.core.annotation.Internal;
import org.jspecify.annotations.Nullable;

import java.lang.ref.WeakReference;
import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.function.Supplier;

/**
 * The state of a compilation, for the code that has no object of the compilation to keep it in.
 *
 * <p>The class loader of the processors can be shared by compilations that run at the same time: KSP gives one to
 * every module of a parallel Gradle build that has the same processors. A static field would then mix their state, and
 * the compilation that finishes first would clear the state of the others. The processing of a compilation runs on a
 * single thread, so the state is kept for each thread.</p>
 *
 * <p>A compilation started from a round of another one, on the same thread, shares the state of the outer one, and
 * resets it when it finishes.</p>
 *
 * <p>A thread of a build daemon outlives the class loader of the processors, so the thread only refers to the state
 * weakly. The state is held here, and is collected with the class loader even if a compilation never reset it.</p>
 *
 * @param <T> The type of the state
 * @author Graeme Rocher
 * @since 5.3.4
 */
@Internal
public final class CompilationState<T> {

    private final Supplier<T> initial;
    private final Map<Thread, T> states = Collections.synchronizedMap(new WeakHashMap<>());
    // an instance of this class is kept in a static field
    @SuppressWarnings("ThreadLocalUsage")
    private final ThreadLocal<@Nullable WeakReference<T>> current = new ThreadLocal<>();

    /**
     * @param initial Creates the state a compilation starts with, which must not refer to the thread
     */
    public CompilationState(Supplier<T> initial) {
        this.initial = initial;
    }

    /**
     * @return The state of the compilation that runs on the current thread
     */
    public T get() {
        WeakReference<T> reference = current.get();
        T state = reference == null ? null : reference.get();
        if (state == null) {
            state = initial.get();
            states.put(Thread.currentThread(), state);
            current.set(new WeakReference<>(state));
        }
        return state;
    }

    /**
     * Forgets the state of the compilation that runs on the current thread, once it is over.
     */
    public void reset() {
        states.remove(Thread.currentThread());
        current.remove();
    }
}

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
package io.micronaut.context;

import io.micronaut.core.annotation.Internal;
import org.jspecify.annotations.Nullable;

import java.util.HashMap;
import java.util.Map;

/**
 * Tracks which thread is creating a bean and which bean each blocked thread is waiting for, across scopes.
 *
 * <p>A scope that makes concurrent first callers wait for the creating thread (such as the refresh scope) can
 * otherwise deadlock against a scope that holds a monitor through initialization (such as the singleton scope):
 * thread A creating a refreshable bean waits for a singleton that thread B is initializing, while B's
 * initialization resolves the refreshable bean and waits for A. Neither scope can see the other's wait, so both
 * register their creator and their waits here, keyed by an opaque scope-specific key, and a wait that would
 * close a cycle is refused instead of blocking forever. Entries exist only while a creation or a wait is in
 * flight, so nothing here outlives the beans it tracks.</p>
 *
 * @since 5.3.0
 */
@Internal
public final class BeanCreationWaitGraph {

    private static final Object MUTEX = new Object();
    /** Guarded by {@link #MUTEX}: the thread creating the bean identified by each key. */
    private static final Map<Object, Thread> CREATORS = new HashMap<>();
    /** Guarded by {@link #MUTEX}: the key of the bean each waiting thread is blocked on. */
    private static final Map<Thread, Object> WAITING_FOR = new HashMap<>();

    private BeanCreationWaitGraph() {
    }

    /**
     * Records {@code thread} as the creator of the bean identified by {@code key}.
     *
     * @param key    The scope-specific key identifying the bean being created
     * @param thread The creating thread
     */
    public static void registerCreator(Object key, Thread thread) {
        synchronized (MUTEX) {
            CREATORS.put(key, thread);
        }
    }

    /**
     * Removes the creator recorded for {@code key}, if it is still {@code thread}.
     *
     * @param key    The scope-specific key identifying the bean that was being created
     * @param thread The creating thread
     */
    public static void finishCreation(Object key, Thread thread) {
        synchronized (MUTEX) {
            CREATORS.remove(key, thread);
        }
    }

    /**
     * The thread currently creating the bean identified by {@code key}, if any.
     *
     * @param key The scope-specific key identifying the bean
     * @return The creating thread, or {@code null} if no creation is in flight for the key
     */
    public static @Nullable Thread creatorOf(Object key) {
        synchronized (MUTEX) {
            return CREATORS.get(key);
        }
    }

    /**
     * Records that {@code waiter} is about to block until the bean identified by {@code key} has been created,
     * unless that wait would close a cycle: following creator-to-wait edges from the creator of {@code key}
     * leads back to {@code waiter}, in which case blocking would deadlock and the caller must fail instead.
     * The edge is recorded against the key rather than the creator thread, so it stays correct if the creator
     * finishes and another thread takes over the creation while the waiter is still blocked.
     *
     * @param waiter The thread about to block
     * @param key    The scope-specific key identifying the bean being waited for
     * @return {@code true} if the wait was recorded and the caller may block, {@code false} if it would deadlock
     */
    public static boolean registerWait(Thread waiter, Object key) {
        synchronized (MUTEX) {
            Thread next = CREATORS.get(key);
            while (next != null && next != waiter) {
                Object waitingFor = WAITING_FOR.get(next);
                next = waitingFor == null ? null : CREATORS.get(waitingFor);
            }
            if (next == waiter) {
                return false;
            }
            WAITING_FOR.put(waiter, key);
            return true;
        }
    }

    /**
     * Removes the wait recorded for {@code waiter}, once it is no longer blocked.
     *
     * @param waiter The thread that was waiting
     */
    public static void unregisterWait(Thread waiter) {
        synchronized (MUTEX) {
            WAITING_FOR.remove(waiter);
        }
    }
}

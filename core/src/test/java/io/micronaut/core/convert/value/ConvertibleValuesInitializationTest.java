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
package io.micronaut.core.convert.value;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Initializing a {@link ConvertibleValuesMap} class initializes {@link ConvertibleValues} first, so initializing
 * {@link ConvertibleValues} must not need a map class: a thread starting from each end would deadlock, as the main
 * thread and a scheduler thread of an application did. The classes of the package are defined again in a class loader
 * of their own, so that they are initialized afresh.
 */
class ConvertibleValuesInitializationTest {

    private static final String PACKAGE = ConvertibleValues.class.getPackageName() + '.';
    private static final long DEADLOCK_TIMEOUT_SECONDS = 10;

    @Test
    void initializingTheValuesInitializesNoOtherImplementation() throws Exception {
        PackageClassLoader loader = new PackageClassLoader(getClass().getClassLoader());

        Class<?> valuesType = Class.forName(ConvertibleValues.class.getName(), true, loader);

        assertNull(loader.loaded(ConvertibleValuesMap.class.getName()), "initializing the values loaded the map class");
        for (Class<?> type : loader.defined()) {
            if (type != valuesType && valuesType.isAssignableFrom(type)) {
                // Only the initialization of the interface can reach an anonymous class of it
                assertTrue(type.isAnonymousClass(), () -> "initializing the values loaded the implementation " + type.getName()
                    + ", which another thread could initialize first");
            }
        }
    }

    /**
     * Holds each thread where a deadlock would need it: the first thread inside the initialization of
     * {@link ConvertibleValues}, at the first class it loads, while the second thread starts initializing the map class.
     * The deterministic check is {@link #initializingTheValuesInitializesNoOtherImplementation()}: this test can pass with
     * a deadlocking implementation if the map thread is held for longer than the values thread waits for it.
     */
    @ParameterizedTest
    @ValueSource(classes = {ConvertibleValuesMap.class, MutableConvertibleValuesMap.class})
    void initializingTheValuesAndAMapConcurrentlyDoesNotDeadlock(Class<?> mapType) throws Exception {
        CountDownLatch valuesInitializing = new CountDownLatch(1);
        CountDownLatch mapInitializing = new CountDownLatch(1);
        PackageClassLoader loader = new PackageClassLoader(getClass().getClassLoader());
        // Load and link the interface first, so that the first class the values thread loads is one its static
        // initializer needs, after the interface is marked as being initialized
        Class<?> valuesType = Class.forName(ConvertibleValues.class.getName(), false, loader);
        assertTrue(valuesType.getDeclaredMethods().length > 0);
        AtomicReference<Throwable> failure = new AtomicReference<>();

        Thread valuesThread = new Thread(() -> {
            try {
                Class.forName(valuesType.getName(), true, loader);
            } catch (Throwable e) {
                failure.compareAndSet(null, e);
            }
        }, "initialize-values");
        loader.pauseFirstLoad(valuesThread, () -> {
            valuesInitializing.countDown();
            await(mapInitializing);
            // The map thread can only mark the map class as being initialized once it has loaded it: give it time to
            // get there before this thread goes on
            sleep();
        });
        Thread mapThread = new Thread(() -> {
            try {
                await(valuesInitializing);
                mapInitializing.countDown();
                Class.forName(mapType.getName(), true, loader);
            } catch (Throwable e) {
                failure.compareAndSet(null, e);
            }
        }, "initialize-" + mapType.getSimpleName());
        valuesThread.setDaemon(true);
        mapThread.setDaemon(true);
        valuesThread.start();
        mapThread.start();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(DEADLOCK_TIMEOUT_SECONDS);
        valuesThread.join(TimeUnit.SECONDS.toMillis(DEADLOCK_TIMEOUT_SECONDS));
        mapThread.join(Math.max(1, TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime())));

        if (valuesThread.isAlive() || mapThread.isAlive()) {
            fail("Class initialization deadlocked: " + valuesThread.getName() + " is " + valuesThread.getState()
                + ", " + mapThread.getName() + " is " + mapThread.getState());
        }
        assertNull(failure.get(), () -> "Initialization failed: " + failure.get());
        assertTrue(loader.pausedLoad(), "the values thread never loaded a class while initializing the interface");

        Object empty = valuesType.getField("EMPTY").get(null);
        assertSame(empty, valuesType.getMethod("empty").invoke(null));
        Class<?> map = Class.forName(ConvertibleValuesMap.class.getName(), true, loader);
        Object emptyMap = map.getMethod("empty").invoke(null);
        assertSame(map, emptyMap.getClass());
        assertEquals(empty, emptyMap);
    }

    @ParameterizedTest
    @ValueSource(strings = {"name", ""})
    void emptyValuesHaveNoValues(String name) {
        ConvertibleValues<Object> empty = ConvertibleValues.empty();

        assertSame(ConvertibleValues.EMPTY, empty);
        assertTrue(empty.isEmpty());
        assertTrue(empty.names().isEmpty());
        assertTrue(empty.values().isEmpty());
        assertFalse(empty.contains(name));
        assertNull(empty.getValue(name));
        assertTrue(empty.get(name, String.class).isEmpty());
        assertTrue(empty.get(name, Integer.class).isEmpty());
        assertFalse(empty.iterator().hasNext());
        assertEquals(Collections.emptyMap(), empty.asMap());
        assertEquals(Collections.emptyMap(), empty.asMap(String.class, String.class));
        assertTrue(empty.asProperties().isEmpty());
        assertTrue(empty.subMap(name, Object.class).isEmpty());
        assertEquals(Object.class, empty.getValueType());
        empty.forEach((key, value) -> fail("No values expected, got " + key));
    }

    @Test
    void theEmptyMapIsAMapEqualToTheEmptyValues() {
        ConvertibleValues<Object> empty = ConvertibleValuesMap.empty();

        ConvertibleValuesMap<Object> map = (ConvertibleValuesMap<Object>) empty;
        assertSame(ConvertibleValuesMap.class, map.getClass());
        assertSame(map, ConvertibleValuesMap.empty());
        assertSame(map, ConvertibleValues.of(null));
        assertTrue(map.isEmpty());
        assertEquals(ConvertibleValues.EMPTY, map);
        assertEquals(map, ConvertibleValues.EMPTY);
        assertEquals(ConvertibleValues.empty(), ConvertibleValues.of(Map.of()));
        assertEquals(ConvertibleValues.of(Map.of()), ConvertibleValues.empty());
        assertEquals(ConvertibleValues.of(Map.of()).hashCode(), ConvertibleValues.EMPTY.hashCode());
        assertEquals(map.hashCode(), ConvertibleValues.EMPTY.hashCode());
        assertNotEquals(ConvertibleValues.EMPTY, ConvertibleValues.of(Map.of("name", "value")));
        assertNotEquals(ConvertibleValues.of(Map.of("name", "value")), ConvertibleValues.EMPTY);
        // A subclass is not equal to a ConvertibleValuesMap, so not to the empty values either
        assertNotEquals(ConvertibleValues.EMPTY, new MutableConvertibleValuesMap<>());
        assertNotEquals(new MutableConvertibleValuesMap<>(), ConvertibleValues.EMPTY);
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(DEADLOCK_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                throw new IllegalStateException("The other thread did not start");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private static void sleep() {
        try {
            Thread.sleep(500);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    /**
     * Defines the classes of the package itself, so that they are initialized afresh, and can hold one thread at the
     * first class it loads. It is parallel capable, so that a held thread does not hold the loader's lock.
     */
    private static final class PackageClassLoader extends ClassLoader {

        static {
            registerAsParallelCapable();
        }

        private final List<Class<?>> defined = new CopyOnWriteArrayList<>();
        private volatile Thread pausedThread;
        private volatile Runnable pause;
        private volatile boolean paused;

        PackageClassLoader(ClassLoader parent) {
            super(parent);
        }

        void pauseFirstLoad(Thread thread, Runnable pause) {
            this.pause = pause;
            this.pausedThread = thread;
        }

        boolean pausedLoad() {
            return paused;
        }

        List<Class<?>> defined() {
            return defined;
        }

        @Nullable Class<?> loaded(String name) {
            return findLoadedClass(name);
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            if (Thread.currentThread() == pausedThread) {
                pausedThread = null;
                paused = true;
                pause.run();
            }
            if (!name.startsWith(PACKAGE)) {
                return super.loadClass(name, resolve);
            }
            synchronized (getClassLoadingLock(name)) {
                Class<?> type = findLoadedClass(name);
                if (type == null) {
                    type = define(name);
                }
                if (resolve) {
                    resolveClass(type);
                }
                return type;
            }
        }

        private Class<?> define(String name) throws ClassNotFoundException {
            try (InputStream in = getParent().getResourceAsStream(name.replace('.', '/') + ".class")) {
                if (in == null) {
                    throw new ClassNotFoundException(name);
                }
                byte[] bytes = in.readAllBytes();
                Class<?> type = defineClass(name, bytes, 0, bytes.length);
                defined.add(type);
                return type;
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
    }
}

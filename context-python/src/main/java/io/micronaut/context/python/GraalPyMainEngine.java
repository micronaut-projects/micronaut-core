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
package io.micronaut.context.python;

import io.micronaut.context.BeanContext;
import org.graalvm.polyglot.Engine;
import org.graalvm.polyglot.HostAccess;
import org.jspecify.annotations.Nullable;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

/**
 * The GraalPy engine of the {@code main} method of a Python class (see {@link PythonMain}), which the application
 * that the method starts uses too: its contexts then find the code that {@code main} parsed, where an engine of
 * their own starts cold.
 *
 * <p>All the contexts of an engine have one host access, compared by identity. The application therefore takes the
 * engine only together with the host access of {@code main}, and only when it would build the same: from the generated
 * target type mappings alone, which have no state, and with no engine configured. Any other application gets an
 * engine of its own.</p>
 */
@SuppressWarnings("ReferenceEquality") // class loaders, host accesses and engines are compared by identity, as Truffle compares them
final class GraalPyMainEngine {

    private static final AtomicReference<@Nullable GraalPyMainEngine> CURRENT = new AtomicReference<>();

    private final ClassLoader classLoader;
    private final List<Class<?>> mappingTypes;
    private final List<PythonFunctionalInterfaceProvider.Entry> functionalInterfaces;
    private final HostAccess hostAccess;
    private final Engine engine;

    private GraalPyMainEngine(ClassLoader classLoader) {
        Collection<TargetTypeMapping<?>> mappings = GraalPyHostAccessFactory.mergeTargetTypeMappings(List.of(), classLoader);
        this.classLoader = classLoader;
        this.mappingTypes = types(mappings);
        this.functionalInterfaces = GraalPyHostAccessFactory.functionalInterfaces(classLoader);
        this.hostAccess = new GraalPyHostAccessFactory().hostAccess(mappings, classLoader, functionalInterfaces);
        this.engine = GraalPyEngineFactory.buildPythonEngine();
    }

    /**
     * Creates the engine of a main method, which an application started later may take.
     *
     * @param classLoader The class loader of the generated classes
     * @return The engine, to {@linkplain #release() release} once the context of the main method is closed
     */
    static GraalPyMainEngine create(ClassLoader classLoader) {
        GraalPyMainEngine created = new GraalPyMainEngine(classLoader);
        CURRENT.set(created);
        return created;
    }

    /**
     * The host access of the main method, when an application would build the same.
     *
     * @param classLoader The class loader of the application
     * @param mappings The target type mappings of the application
     * @param functionalInterfaces The functional interfaces of the generated providers
     * @return The host access, or {@code null} when the application needs its own
     */
    static @Nullable HostAccess hostAccess(ClassLoader classLoader,
                                           Collection<TargetTypeMapping<?>> mappings,
                                           List<PythonFunctionalInterfaceProvider.Entry> functionalInterfaces) {
        GraalPyMainEngine main = CURRENT.get();
        if (main == null || main.classLoader != classLoader || !main.functionalInterfaces.equals(functionalInterfaces)) {
            return null;
        }
        List<Class<?>> types = types(mappings);
        return main.mappingTypes.equals(types) && GraalPyWarmEngine.statefulMapping(types) == null ? main.hostAccess : null;
    }

    /**
     * The engine of the main method, when an application takes its host access and configures no engine.
     *
     * @param beanContext The application
     * @param options The engine configuration of the application
     * @param hostAccess The host access of the application, resolved only when no bean is a target type mapping: such a
     *                   bean may depend on the engine
     * @return The engine, or {@code null} when the application needs its own
     */
    static @Nullable Engine engine(BeanContext beanContext, Map<String, Object> options, Supplier<HostAccess> hostAccess) {
        GraalPyMainEngine main = CURRENT.get();
        if (main == null || !options.isEmpty() || beanContext.containsBean(TargetTypeMapping.class) || main.hostAccess != hostAccess.get()) {
            return null;
        }
        return main.engine;
    }

    HostAccess hostAccess() {
        return hostAccess;
    }

    Engine engine() {
        return engine;
    }

    /**
     * Offers the engine to no further application.
     */
    void withdraw() {
        CURRENT.compareAndSet(this, null);
    }

    /**
     * {@linkplain #withdraw() Withdraws} the engine, and closes it once no context uses it.
     */
    void release() {
        withdraw();
        PythonContextRegistry.onNoContexts(engine, () -> GraalPyEngineFactory.closeEngine(engine));
    }

    private static List<Class<?>> types(Collection<TargetTypeMapping<?>> mappings) {
        return mappings.stream().<Class<?>>map(Object::getClass).toList();
    }
}

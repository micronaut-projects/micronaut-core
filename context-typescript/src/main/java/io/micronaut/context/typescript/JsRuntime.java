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

import io.micronaut.core.annotation.Experimental;
import org.jspecify.annotations.Nullable;

/**
 * The event loops the Java types generated for TypeScript classes run on. A generated type has the constructor of the
 * TypeScript class and nothing else to be created with, so it finds the loops here, as the types generated for Python
 * find their runtime: one runtime is current for the process.
 */
@Experimental
public final class JsRuntime implements AutoCloseable {

    private static volatile @Nullable JsRuntime current;

    private final JsEventLoopGroup group;

    private JsRuntime(JsEventLoopGroup group) {
        this.group = group;
    }

    /**
     * Makes a group of event loops the one generated types use.
     *
     * @param group The event loops, with the modules of the application
     * @return The runtime. Closing it closes the loops.
     */
    public static synchronized JsRuntime start(JsEventLoopGroup group) {
        if (current != null) {
            throw new IllegalStateException("A TypeScript runtime is already running");
        }
        JsRuntime runtime = new JsRuntime(group);
        current = runtime;
        return runtime;
    }

    /**
     * @return The running runtime
     */
    public static JsRuntime current() {
        JsRuntime runtime = current;
        if (runtime == null) {
            throw new IllegalStateException("No TypeScript runtime is running");
        }
        return runtime;
    }

    /**
     * Called by the constructor of a generated type.
     *
     * @param module The absolute path of the module that exports the class
     * @param exportName The name the class is exported with
     * @param dependencies What the constructor of the class is given
     * @return The JavaScript objects of the bean, one for each loop, none created yet
     */
    public static JsBean bean(String module, String exportName, Object... dependencies) {
        return new JsBean(current().group, module, exportName, dependencies);
    }

    /**
     * @return The event loops
     */
    public JsEventLoopGroup group() {
        return group;
    }

    @Override
    public void close() {
        synchronized (JsRuntime.class) {
            if (current == this) {
                current = null;
            }
        }
        group.close();
    }
}

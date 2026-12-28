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
package io.micronaut.context;

import io.micronaut.core.annotation.Internal;
import io.micronaut.core.io.service.MicronautMetaServiceLoaderUtils;
import io.micronaut.core.util.ExceptionUtils;
import io.micronaut.inject.BeanDefinitionReference;
import org.jspecify.annotations.Nullable;

import java.util.List;

/**
 * The default implementation of {@link BeanDefinitionsProvider}.
 *
 * @author Denis Stepanov
 * @since 5.0
 */
@Internal
public final class DefaultBeanDefinitionsProvider implements BeanDefinitionsProvider {

    private final boolean ownThread;

    /**
     * Reads the definitions on the calling thread and the common pool.
     */
    public DefaultBeanDefinitionsProvider() {
        this(false);
    }

    /**
     * Reads the definitions on a thread of its own, if asked to, so that nothing of the caller is on the stack that
     * initializes them. A definition keeps the failure of its static initializer, such as a missing optional dependency,
     * in a static field, and one compiled before 5.3.0 keeps it with its backtrace, which refers to every class on that
     * stack. In development mode the definitions of the parent tier outlive the application's classes, which such a
     * failure would keep reachable.
     *
     * @param ownThread Whether to read the definitions on a thread of its own
     * @since 5.3.4
     */
    public DefaultBeanDefinitionsProvider(boolean ownThread) {
        this.ownThread = ownThread;
    }

    @Override
    public List<BeanDefinitionReference<?>> provide(ClassLoader classLoader) {
        return ownThread ? new Read(classLoader).onOwnThread() : read(classLoader);
    }

    private static List<BeanDefinitionReference<?>> read(ClassLoader classLoader) {
        List<BeanDefinitionReference> result = MicronautMetaServiceLoaderUtils.findMetaMicronautServiceEntries(
            classLoader,
            BeanDefinitionReference.class,
            BeanDefinitionReference::isPresent
        );
        return (List) result;
    }

    /**
     * One read of the definitions on a thread of its own, which ends with the read. What it throws is rethrown,
     * unchanged, to the caller.
     */
    private static final class Read implements Runnable {
        private final ClassLoader classLoader;
        // written before the thread ends, read after joining it
        private List<BeanDefinitionReference<?>> references = List.of();
        @Nullable
        private Throwable failure;

        Read(ClassLoader classLoader) {
            this.classLoader = classLoader;
        }

        @Override
        @SuppressWarnings("java:S1181") // rethrown, unchanged, on the calling thread
        public void run() {
            try {
                references = read(classLoader);
            } catch (Throwable e) {
                failure = e;
            }
        }

        @SuppressWarnings("java:S2142") // the interrupt is restored once the read has ended
        List<BeanDefinitionReference<?>> onOwnThread() {
            Thread thread = Thread.ofPlatform()
                .name("micronaut-bean-definitions")
                .daemon()
                .inheritInheritableThreadLocals(false)
                .unstarted(this);
            // code that names no class loader uses the one of the thread, as on the calling thread
            thread.setContextClassLoader(Thread.currentThread().getContextClassLoader());
            thread.start();
            boolean interrupted = false;
            while (true) {
                try {
                    thread.join();
                    break;
                } catch (InterruptedException e) {
                    // the read does not end early, as it would not on the calling thread, which stays interrupted
                    interrupted = true;
                }
            }
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
            if (failure != null) {
                return ExceptionUtils.sneakyThrow(failure);
            }
            return references;
        }
    }

}

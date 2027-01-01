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

import io.micronaut.context.ApplicationContext;
import io.micronaut.context.ApplicationContextConfiguration;
import io.micronaut.context.ApplicationContextConfigurer;
import io.micronaut.context.BeanContext;
import io.micronaut.context.DefaultBeanContext;
import io.micronaut.context.annotation.ContextConfigurer;
import io.micronaut.core.annotation.Internal;

import java.lang.ref.WeakReference;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Remembers the application contexts of this JVM, for a bean written in TypeScript that is called in one that has not
 * started the run time. A context that only reads configuration, as the one that imports the configuration of an
 * application or its bootstrap context, starts no bean ahead of its use and tells no listener of the beans it creates.
 *
 * @since 5.4.0
 */
@Internal
@ContextConfigurer
public final class JsContextConfigurer implements ApplicationContextConfigurer {

    // Weakly held: a context whose start fails is never closed, and would stay
    private static final List<WeakReference<BeanContext>> CONTEXTS = new CopyOnWriteArrayList<>();

    @Override
    public void configure(ApplicationContext applicationContext) {
        CONTEXTS.removeIf(context -> context.get() == null);
        CONTEXTS.add(new WeakReference<>(applicationContext));
    }

    /**
     * Whether a context only reads the configuration of an application: the bootstrap context, and the one a
     * configuration is imported with. Both start no bean and tell of none, and are told to have no bootstrap context
     * of their own, which nothing says of an application that only starts its beans when they are used.
     *
     * @param context The context
     * @return Whether it only reads configuration
     */
    static boolean isOfConfiguration(BeanContext context) {
        return context.getContextConfiguration() instanceof ApplicationContextConfiguration configuration
            && !configuration.eventsEnabled() && !configuration.eagerBeansEnabled() && Boolean.FALSE.equals(configuration.isBootstrapEnvironmentEnabled());
    }

    /**
     * @return The contexts that are starting or running
     */
    static List<BeanContext> contexts() {
        return CONTEXTS.stream().map(WeakReference::get).filter(Objects::nonNull)
            .filter(context -> !(context instanceof DefaultBeanContext started && started.isStoppingOrStopped())).toList();
    }
}

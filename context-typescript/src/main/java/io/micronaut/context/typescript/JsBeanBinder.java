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

import io.micronaut.aop.Intercepted;
import io.micronaut.context.BeanProvider;
import io.micronaut.context.annotation.Prototype;
import io.micronaut.context.event.BeanCreatedEvent;
import io.micronaut.context.event.BeanCreatedEventListener;
import io.micronaut.context.event.BeanInitializedEventListener;
import io.micronaut.context.event.BeanInitializingEvent;
import io.micronaut.context.exceptions.BeanInstantiationException;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.order.Ordered;
import io.micronaut.inject.BeanDefinition;
import jakarta.inject.Singleton;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Gives every bean written in TypeScript the event loops of the application as it is created, so that the Java type
 * generated for a class reaches no static to find them and two applications in one JVM each run their own JavaScript.
 */
@Singleton
@Internal
final class JsBeanBinder implements BeanCreatedEventListener<JsBeanHolder>, BeanInitializedEventListener<JsBeanHolder>, Ordered {

    private static final Logger LOG = LoggerFactory.getLogger(JsBeanBinder.class);

    private final BeanProvider<JsRuntime> runtime;
    private final JsConfiguration configuration;

    JsBeanBinder(BeanProvider<JsRuntime> runtime, JsConfiguration configuration) {
        this.runtime = runtime;
        this.configuration = configuration;
    }

    @Override
    public int getOrder() {
        // before any listener of the application, which may call the bean it is told of
        return Ordered.HIGHEST_PRECEDENCE;
    }

    @Override
    public JsBeanHolder onInitialized(BeanInitializingEvent<JsBeanHolder> event) {
        JsBeanHolder holder = event.getBean();
        // The bean has no event loops until it is created. What a listener calls on it before then is kept, and
        // every loop makes the call on its object, as with what Micronaut itself calls while it creates the bean.
        holder.micronautJsBean().initializing();
        return holder;
    }

    @Override
    public JsBeanHolder onCreated(BeanCreatedEvent<JsBeanHolder> event) {
        JsBeanHolder holder = event.getBean();
        JsBean bean = holder.micronautJsBean();
        bean.bind(runtime.get().group());
        if (holder instanceof Intercepted) {
            // Advice is in the Java type Micronaut wrote around the generated one, which TypeScript never calls:
            // the JavaScript objects are told which methods to call through it
            bean.advised(holder, event.getBeanDefinition().getExecutableMethods());
        }
        // what Micronaut called as it created the bean runs now, and fails the bean if it fails: with the exception
        // a Java bean fails with whose method that runs after injection throws
        try {
            bean.created(isLocked(event.getBeanDefinition()));
        } catch (Exception e) {
            throw new BeanInstantiationException("Error instantiating bean of type [" + event.getBeanDefinition().getBeanType().getName() + "]: " + e.getMessage(), e);
        }
        if (configuration.isWarmUp()) {
            // nothing waits for it: a loop that is called first creates its object itself
            bean.warmUp().whenComplete((ignored, failure) -> {
                if (failure != null) {
                    LOG.warn("Failed to create the JavaScript objects of [{}] ahead of the first call", event.getBeanDefinition().getBeanType().getName(), failure);
                }
            });
        }
        return holder;
    }

    // Whether Micronaut holds a lock as it creates a bean: for one there is one of, in the application or in a scope
    private static boolean isLocked(BeanDefinition<?> definition) {
        // a singleton that is registered as the application runs names no scope
        return definition.isSingleton() || definition.getScopeName().filter(scope -> !scope.equals(Prototype.class.getName())).isPresent();
    }
}

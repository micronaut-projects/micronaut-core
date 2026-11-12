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

import io.micronaut.context.BeanProvider;
import io.micronaut.context.event.BeanCreatedEvent;
import io.micronaut.context.event.BeanCreatedEventListener;
import io.micronaut.context.exceptions.BeanInstantiationException;
import io.micronaut.core.annotation.Internal;
import jakarta.inject.Singleton;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Gives every bean written in TypeScript the event loops of the application as it is created, so that the Java type
 * generated for a class reaches no static to find them and two applications in one JVM each run their own JavaScript.
 */
@Singleton
@Internal
final class JsBeanBinder implements BeanCreatedEventListener<JsBeanHolder> {

    private static final Logger LOG = LoggerFactory.getLogger(JsBeanBinder.class);

    private final BeanProvider<JsRuntime> runtime;
    private final JsConfiguration configuration;

    JsBeanBinder(BeanProvider<JsRuntime> runtime, JsConfiguration configuration) {
        this.runtime = runtime;
        this.configuration = configuration;
    }

    @Override
    public JsBeanHolder onCreated(BeanCreatedEvent<JsBeanHolder> event) {
        JsBeanHolder holder = event.getBean();
        JsBean bean = holder.micronautJsBean();
        bean.bind(runtime.get().group());
        // what Micronaut called as it created the bean runs now, and fails the bean if it fails: with the exception
        // a Java bean fails with whose method that runs after injection throws
        try {
            bean.created();
        } catch (RuntimeException e) {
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
}

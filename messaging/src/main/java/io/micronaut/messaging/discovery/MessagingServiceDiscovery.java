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
package io.micronaut.messaging.discovery;

import io.micronaut.context.annotation.Requires;
import io.micronaut.context.event.ApplicationEventPublisher;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.annotation.Order;
import io.micronaut.core.order.Ordered;
import io.micronaut.discovery.EmbeddedApplicationInstance;
import io.micronaut.discovery.event.ServiceReadyEvent;
import io.micronaut.discovery.event.ServiceStoppedEvent;
import io.micronaut.messaging.MessagingApplication;
import io.micronaut.runtime.event.ApplicationShutdownEvent;
import io.micronaut.runtime.event.ApplicationStartupEvent;
import io.micronaut.runtime.event.annotation.EventListener;
import jakarta.inject.Singleton;
import org.jspecify.annotations.Nullable;

import java.util.concurrent.atomic.AtomicReference;

/**
 * Publishes {@link ServiceReadyEvent} and {@link ServiceStoppedEvent} for a named {@link MessagingApplication}.
 *
 * @since 5.4.0
 */
@Singleton
@Internal
@Requires(classes = EmbeddedApplicationInstance.class)
@Order(Ordered.LOWEST_PRECEDENCE)
final class MessagingServiceDiscovery {

    private final ApplicationEventPublisher<ServiceReadyEvent> readyEventPublisher;
    private final ApplicationEventPublisher<ServiceStoppedEvent> stoppedEventPublisher;
    private final AtomicReference<@Nullable MessagingApplicationInstance> readyInstance = new AtomicReference<>();

    MessagingServiceDiscovery(ApplicationEventPublisher<ServiceReadyEvent> readyEventPublisher,
                              ApplicationEventPublisher<ServiceStoppedEvent> stoppedEventPublisher) {
        this.readyEventPublisher = readyEventPublisher;
        this.stoppedEventPublisher = stoppedEventPublisher;
    }

    @EventListener
    void onStart(ApplicationStartupEvent event) {
        if (event.getSource() instanceof MessagingApplication application) {
            application.getApplicationConfiguration().getName().ifPresent(name -> {
                var instance = new MessagingApplicationInstance(name, application);
                readyInstance.set(instance);
                readyEventPublisher.publishEvent(new ServiceReadyEvent(instance));
            });
        }
    }

    @EventListener
    void onStop(ApplicationShutdownEvent event) {
        if (event.getSource() instanceof MessagingApplication) {
            // the shutdown event can be published more than once while the context stops
            MessagingApplicationInstance instance = readyInstance.getAndSet(null);
            if (instance != null) {
                stoppedEventPublisher.publishEvent(new ServiceStoppedEvent(instance));
            }
        }
    }
}

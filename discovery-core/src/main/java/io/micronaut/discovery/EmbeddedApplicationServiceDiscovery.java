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
package io.micronaut.discovery;

import io.micronaut.context.event.ApplicationEventPublisher;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.annotation.Order;
import io.micronaut.core.order.Ordered;
import io.micronaut.discovery.event.ServiceReadyEvent;
import io.micronaut.discovery.event.ServiceStoppedEvent;
import io.micronaut.runtime.EmbeddedApplication;
import io.micronaut.runtime.event.ApplicationShutdownEvent;
import io.micronaut.runtime.event.ApplicationStartupEvent;
import io.micronaut.runtime.event.annotation.EventListener;
import io.micronaut.runtime.server.EmbeddedServer;
import jakarta.inject.Singleton;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Publishes {@link ServiceReadyEvent} and {@link ServiceStoppedEvent} for a named {@link EmbeddedApplication} that is not
 * an {@link EmbeddedServer}, such as a messaging application. A server publishes these events itself.
 *
 * @since 5.4.0
 */
@Singleton
@Internal
@Order(Ordered.LOWEST_PRECEDENCE)
final class EmbeddedApplicationServiceDiscovery {

    private final ApplicationEventPublisher<ServiceReadyEvent> readyEventPublisher;
    private final ApplicationEventPublisher<ServiceStoppedEvent> stoppedEventPublisher;
    private final Map<EmbeddedApplication<?>, ActiveApplication> activeApplications =
        Collections.synchronizedMap(new IdentityHashMap<>());

    EmbeddedApplicationServiceDiscovery(ApplicationEventPublisher<ServiceReadyEvent> readyEventPublisher,
                                        ApplicationEventPublisher<ServiceStoppedEvent> stoppedEventPublisher) {
        this.readyEventPublisher = readyEventPublisher;
        this.stoppedEventPublisher = stoppedEventPublisher;
    }

    @EventListener
    void onStart(ApplicationStartupEvent event) {
        EmbeddedApplication<?> application = event.getSource();
        if (!(application instanceof EmbeddedServer)) {
            application.getApplicationConfiguration().getName().ifPresent(name -> {
                ActiveApplication active = activeApplications.computeIfAbsent(application, app ->
                    new ActiveApplication(new DefaultEmbeddedApplicationInstance(name, app), new AtomicBoolean()));
                // the startup event is published again if a running application is started again
                if (active.readyPublished.compareAndSet(false, true)) {
                    try {
                        readyEventPublisher.publishEvent(new ServiceReadyEvent(active.instance));
                    } catch (Throwable e) {
                        // The next start publishes the event again, for the listeners that did not get it. The
                        // instance stays the same, for the listeners that did.
                        active.readyPublished.set(false);
                        throw e;
                    }
                }
            });
        }
    }

    @EventListener
    void onStop(ApplicationShutdownEvent event) {
        if (!(event.getSource() instanceof EmbeddedServer)) {
            // the shutdown event can be published more than once while the context stops
            ActiveApplication active = activeApplications.remove(event.getSource());
            if (active != null) {
                stoppedEventPublisher.publishEvent(new ServiceStoppedEvent(active.instance));
            }
        }
    }

    private record ActiveApplication(EmbeddedApplicationInstance instance, AtomicBoolean readyPublished) {
    }
}

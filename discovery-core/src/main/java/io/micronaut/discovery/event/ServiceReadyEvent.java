/*
 * Copyright 2017-2020 original authors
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
package io.micronaut.discovery.event;

import io.micronaut.discovery.ServiceInstance;

/**
 * An event fired when a service has completed starting and is ready to service requests.
 *
 * <p>The event is only fired if {@code micronaut.application.name} is configured. For a server it exposes an
 * {@link io.micronaut.discovery.EmbeddedServerInstance}. For an application without a server, such as a
 * messaging application, it exposes an {@link io.micronaut.discovery.EmbeddedApplicationInstance}.</p>
 *
 * @author graemerocher
 * @since 1.0
 */
public class ServiceReadyEvent extends AbstractServiceInstanceEvent {

    /**
     * Constructs a prototypical Event.
     *
     * @param source The object on which the Event initially occurred.
     * @throws IllegalArgumentException if source is null.
     */

    public ServiceReadyEvent(ServiceInstance source) {
        super(source);
    }
}

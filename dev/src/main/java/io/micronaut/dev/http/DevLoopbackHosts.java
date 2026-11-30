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
package io.micronaut.dev.http;

import io.micronaut.context.annotation.Requires;
import io.micronaut.context.env.DevelopmentActive;
import io.micronaut.context.event.BeanCreatedEvent;
import io.micronaut.context.event.BeanCreatedEventListener;
import io.micronaut.core.annotation.Internal;
import io.micronaut.dev.DevAccess;
import io.micronaut.dev.DevRuntime;
import io.micronaut.http.server.HttpServerConfiguration;
import jakarta.inject.Singleton;

/**
 * Makes the server answer the hosts the development pages answer, {@code micronaut.dev.allowed-hosts}, while it is
 * bound to a loopback address, as development mode binds it, besides those of
 * {@code micronaut.server.allowed-hosts-on-loopback}. {@link DevAccess} answers the server's list too, so both answer
 * one list of hosts. The server asks {@link DevAccess} on every check, so a change of the configuration applies to
 * both at once.
 *
 * @author Jonas Konrad
 * @since 5.3.0
 */
@Internal
@Singleton
@Requires(classes = HttpServerConfiguration.class)
@DevelopmentActive
@Requires(beans = DevRuntime.class)
final class DevLoopbackHosts implements BeanCreatedEventListener<HttpServerConfiguration> {

    private final DevAccess access;

    DevLoopbackHosts(DevRuntime runtime) {
        this.access = runtime.access();
    }

    @Override
    public HttpServerConfiguration onCreated(BeanCreatedEvent<HttpServerConfiguration> event) {
        HttpServerConfiguration configuration = event.getBean();
        configuration.addLoopbackHostNames(access::allowedHostNames);
        return configuration;
    }
}

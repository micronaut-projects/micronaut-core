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
import io.micronaut.context.env.Environment;
import io.micronaut.context.event.BeanCreatedEvent;
import io.micronaut.context.event.BeanCreatedEventListener;
import io.micronaut.core.annotation.Internal;
import io.micronaut.dev.DevAccess;
import io.micronaut.dev.DevRuntime;
import io.micronaut.http.server.HttpServerConfiguration;
import jakarta.inject.Singleton;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Adds the hosts the development pages answer, {@code micronaut.dev.allowed-hosts}, to the hosts the server answers
 * while it is bound to a loopback address, {@code micronaut.server.allowed-hosts-on-loopback}, as development mode
 * binds it. {@link DevAccess} answers the server's list too, so both answer one list of hosts.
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
    private final Environment environment;

    DevLoopbackHosts(DevRuntime runtime, Environment environment) {
        this.access = runtime.access();
        this.environment = environment;
    }

    @Override
    public HttpServerConfiguration onCreated(BeanCreatedEvent<HttpServerConfiguration> event) {
        HttpServerConfiguration configuration = event.getBean();
        Set<String> hosts = new LinkedHashSet<>(configuration.getAllowedHostsOnLoopback());
        hosts.addAll(access.allowedHosts(environment));
        configuration.setAllowedHostsOnLoopback(List.copyOf(hosts));
        return configuration;
    }
}

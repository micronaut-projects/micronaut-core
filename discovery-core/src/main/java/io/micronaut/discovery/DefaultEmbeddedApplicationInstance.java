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

import io.micronaut.core.annotation.Internal;
import io.micronaut.core.convert.value.ConvertibleValues;
import io.micronaut.runtime.ApplicationConfiguration;
import io.micronaut.runtime.EmbeddedApplication;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Optional;

/**
 * Implements the {@link EmbeddedApplicationInstance} interface for any {@link EmbeddedApplication} that is not a server.
 *
 * @since 5.4.0
 */
@Internal
final class DefaultEmbeddedApplicationInstance implements EmbeddedApplicationInstance {

    private static final String SCHEME = "micronaut";
    // keeps the URI opaque, so that no application name can be read as a host and port
    private static final String NAME_PREFIX = "application:";

    private final String id;
    private final EmbeddedApplication<?> application;
    private final ApplicationConfiguration.InstanceConfiguration configuration;
    private final URI uri;

    DefaultEmbeddedApplicationInstance(String id, EmbeddedApplication<?> application) {
        this.id = id;
        this.application = application;
        this.configuration = application.getApplicationConfiguration().getInstance();
        try {
            this.uri = new URI(SCHEME, NAME_PREFIX + id, null);
        } catch (URISyntaxException e) {
            throw new IllegalArgumentException("Invalid application name: " + id, e);
        }
    }

    @Override
    public EmbeddedApplication<?> getEmbeddedApplication() {
        return application;
    }

    @Override
    public String getId() {
        return id;
    }

    @Override
    public URI getURI() {
        return uri;
    }

    @Override
    public Optional<String> getInstanceId() {
        return configuration.getId();
    }

    @Override
    public Optional<String> getZone() {
        return configuration.getZone();
    }

    @Override
    public Optional<String> getGroup() {
        return configuration.getGroup();
    }

    @Override
    public ConvertibleValues<String> getMetadata() {
        return ConvertibleValues.of(configuration.getMetadata());
    }
}

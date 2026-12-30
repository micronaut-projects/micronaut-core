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

import io.micronaut.runtime.EmbeddedApplication;

/**
 * Extended version of the {@link ServiceInstance} interface for an {@link EmbeddedApplication} that is not a
 * server, such as a messaging application.
 *
 * <p>The instance has no network address: {@link #getURI()} only identifies the application, {@link #getHost()}
 * returns an empty string and {@link #getPort()} returns {@code -1}. It is therefore never registered with service
 * discovery by {@link io.micronaut.discovery.registration.AutoRegistration}.</p>
 *
 * @since 5.4.0
 * @see EmbeddedServerInstance
 */
public interface EmbeddedApplicationInstance extends ServiceInstance {

    /**
     * @return A reference to the application
     */
    EmbeddedApplication<?> getEmbeddedApplication();

    /**
     * @return An empty string, since the application has no network address
     */
    @Override
    default String getHost() {
        return "";
    }

    /**
     * @return {@code -1}, since the application has no network address
     */
    @Override
    default int getPort() {
        return -1;
    }
}

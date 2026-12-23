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
package io.micronaut.http.client.internal;

import io.micronaut.context.BeanContext;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.naming.NameUtils;
import io.micronaut.http.client.HttpClientConfiguration;
import io.micronaut.http.client.ServiceHttpClientConfiguration;
import io.micronaut.inject.qualifiers.Qualifiers;

/**
 * Finds the configuration of the client for a client id.
 *
 * @since 5.3.4
 */
@Internal
public final class ClientConfigurationLookup {

    private static final String DEFAULT_NAME = "default";

    private ClientConfigurationLookup() {
    }

    /**
     * Finds the configuration for a client id. The services of {@code micronaut.http.services} are
     * named in kebab case, and the load balancer of a client converts its id to that form, so the
     * configuration of the service must be found for the converted id too. Otherwise, the client
     * would connect to the service without its settings, such as its timeouts.
     *
     * @param beanContext          The bean context
     * @param clientId             The client id, as given to the client
     * @param defaultConfiguration The configuration for an id that has none of its own
     * @return The configuration
     */
    public static HttpClientConfiguration find(BeanContext beanContext, String clientId, HttpClientConfiguration defaultConfiguration) {
        HttpClientConfiguration named = beanContext.findBean(HttpClientConfiguration.class, Qualifiers.byName(clientId)).orElse(null);
        if (clientId.indexOf('/') > -1) {
            // a URL or a path, not a service id
            return named == null ? defaultConfiguration : named;
        }
        // the id that the load balancer uses
        String serviceId = NameUtils.hyphenate(clientId);
        // names match regardless of case, so "fooBar" also finds a service "foobar", and "default"
        // also finds the primary configuration: neither is the configuration that the id selects
        if (named instanceof ServiceHttpClientConfiguration service) {
            if (serviceId.equals(NameUtils.hyphenate(service.getServiceId()))) {
                return named;
            }
        } else if (named != null && !serviceId.equals(DEFAULT_NAME)) {
            return named;
        }
        return beanContext.findBean(ServiceHttpClientConfiguration.class, Qualifiers.byName(serviceId))
            .map(HttpClientConfiguration.class::cast)
            .orElse(defaultConfiguration);
    }
}

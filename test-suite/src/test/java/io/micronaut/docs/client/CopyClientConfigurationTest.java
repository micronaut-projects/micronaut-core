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
package io.micronaut.docs.client;

import io.micronaut.context.ApplicationContext;
import io.micronaut.http.client.HttpClientConfiguration;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CopyClientConfigurationTest {

    @Test
    void overridesRedirectsAndPoolingForOneClient() {
        try (ApplicationContext context = ApplicationContext.run()) {
            HttpClientConfiguration defaults = context.getBean(HttpClientConfiguration.class);

            // tag::copy[]
            HttpClientConfiguration configuration = defaults.copy();
            configuration.setFollowRedirects(false);
            configuration.getConnectionPoolConfiguration().setEnabled(false);
            // end::copy[]

            assertFalse(configuration.isFollowRedirects());
            assertFalse(configuration.getConnectionPoolConfiguration().isEnabled());
            assertTrue(defaults.isFollowRedirects());
            assertTrue(defaults.getConnectionPoolConfiguration().isEnabled());
        }
    }
}

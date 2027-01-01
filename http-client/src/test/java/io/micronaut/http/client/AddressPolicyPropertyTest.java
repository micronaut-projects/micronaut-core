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
package io.micronaut.http.client;

import io.micronaut.context.ApplicationContext;
import io.micronaut.inject.qualifiers.Qualifiers;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * The address policy can only be set in code. The configuration classes exclude it from binding, so
 * it is not listed as a configuration property, and a value for it is ignored. The documentation must
 * keep saying so until the value is supported or refused.
 */
class AddressPolicyPropertyTest {

    @Test
    void aValueForTheDefaultClientIsIgnored() {
        try (ApplicationContext context = ApplicationContext.run(Map.of(
            "micronaut.http.client.address-policy", "public-addresses"))) {
            assertNull(context.getBean(DefaultHttpClientConfiguration.class).getAddressPolicy());
        }
    }

    @Test
    void aValueForAServiceClientIsIgnored() {
        try (ApplicationContext context = ApplicationContext.run(Map.of(
            "micronaut.http.services.foo.url", "https://example.com",
            "micronaut.http.services.foo.address-policy", "public-addresses"))) {
            assertNull(context.getBean(ServiceHttpClientConfiguration.class, Qualifiers.byName("foo")).getAddressPolicy());
        }
    }
}

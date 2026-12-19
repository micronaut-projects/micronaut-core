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
package io.micronaut.docs.client.addresspolicy;

import io.micronaut.context.annotation.Requires;
import io.micronaut.http.client.DefaultHttpClientConfiguration;
import io.micronaut.http.client.HttpClientAddressPolicy;
import io.micronaut.http.client.HttpClientConfiguration;
import jakarta.inject.Singleton;

@Requires(property = "spec.name", value = "AddressPolicySpec")
// tag::clazz[]
@Singleton
public class ExternalHttpClientConfiguration extends HttpClientConfiguration {
    private final ConnectionPoolConfiguration connectionPoolConfiguration;

    public ExternalHttpClientConfiguration(DefaultHttpClientConfiguration defaults) {
        super(defaults); // <1>
        this.connectionPoolConfiguration = defaults.getConnectionPoolConfiguration();
        setAddressPolicy(HttpClientAddressPolicy.publicAddresses()); // <2>
    }

    @Override
    public ConnectionPoolConfiguration getConnectionPoolConfiguration() {
        return connectionPoolConfiguration;
    }
}
// end::clazz[]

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
import io.micronaut.http.HttpStatus;
import io.micronaut.http.client.HttpClient;
import io.micronaut.http.client.annotation.Client;
import io.micronaut.http.client.exceptions.HttpClientException;
import io.micronaut.http.exceptions.HttpStatusException;
import jakarta.inject.Singleton;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.URI;

@Requires(property = "spec.name", value = "AddressPolicySpec")
// tag::clazz[]
@Singleton
public class ExternalFetcher {
    private static final Logger LOG = LoggerFactory.getLogger(ExternalFetcher.class);

    private final HttpClient httpClient;

    public ExternalFetcher(@Client(configuration = ExternalHttpClientConfiguration.class) HttpClient httpClient) { // <1>
        this.httpClient = httpClient;
    }

    public String fetch(String url) {
        try {
            return httpClient.toBlocking().retrieve(url);
        } catch (HttpClientException e) {
            LOG.warn("Fetching a URL from {} failed with {}", URI.create(url).getHost(), e.getClass().getSimpleName()); // <2>
            throw new HttpStatusException(HttpStatus.BAD_GATEWAY, "The URL could not be fetched");
        }
    }
}
// end::clazz[]

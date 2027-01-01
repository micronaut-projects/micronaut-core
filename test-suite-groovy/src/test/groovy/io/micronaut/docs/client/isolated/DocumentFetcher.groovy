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
package io.micronaut.docs.client.isolated

// tag::imports[]
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import io.micronaut.http.client.DefaultHttpClientConfiguration
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.HttpClientRegistry
import jakarta.annotation.PreDestroy
import jakarta.inject.Singleton

import java.time.Duration
// end::imports[]

// tag::class[]
@Singleton
class DocumentFetcher {
    private final HttpClient client

    DocumentFetcher(HttpClientRegistry<?> registry) {
        def configuration = new DefaultHttpClientConfiguration()
        configuration.maxContentLength = 64 * 1024
        configuration.requestTimeout = Duration.ofSeconds(10) // <1>
        client = registry.createIsolatedClient(configuration)
    }

    byte[] fetch(URI documentUrl) {
        validate(documentUrl) // <2>
        HttpResponse<byte[]> response = client.toBlocking().exchange(HttpRequest.GET(documentUrl), byte[])
        if (response.code() != 200) { // <3>
            throw new IllegalStateException("Unexpected status ${response.code()}") // no URL: it may carry credentials
        }
        response.body()
    }

    protected void validate(URI documentUrl) {
        if (!'https'.equalsIgnoreCase(documentUrl.scheme) || documentUrl.host == null) {
            throw new IllegalArgumentException('Only absolute https URLs with a host are allowed')
        }
        if (documentUrl.port != -1 && documentUrl.port != 443) {
            throw new IllegalArgumentException('Only the default https port is allowed')
        }
    }

    @PreDestroy
    void close() { // <4>
        client.close()
    }
}
// end::class[]

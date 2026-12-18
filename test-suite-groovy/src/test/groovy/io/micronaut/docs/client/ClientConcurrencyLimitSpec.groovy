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
package io.micronaut.docs.client

import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Requires
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Get
import io.micronaut.http.client.DefaultHttpClientConfiguration
import io.micronaut.http.client.HttpClient
import io.micronaut.runtime.server.EmbeddedServer
import spock.lang.Specification

class ClientConcurrencyLimitSpec extends Specification {

    void 'request uses configured limit'() {
        given:
        def server = ApplicationContext.run(EmbeddedServer, ['spec.name': 'ClientConcurrencyLimitSpec'])
        def fetcher = new InventoryFetcher()
        String inventoryUrl = "${server.URL}/inventory"

        expect:
        fetcher.fetch(inventoryUrl) == 'available'
        fetcher.fetch(inventoryUrl) == 'available'
        // another client of the same configuration shares its permits
        HttpClient.create(null, fetcher.configuration).withCloseable { it.toBlocking().retrieve(inventoryUrl) } == 'available'
        fetcher.configuration.concurrencyLimiter.maxConcurrent == 64
        fetcher.configuration.concurrencyLimiter.acquiredCount == 3

        cleanup:
        fetcher?.close()
        server?.close()
    }

    // tag::limit[]
    static class InventoryFetcher implements AutoCloseable {
        // keep one configuration: the clients created from it share its 64 permits
        final DefaultHttpClientConfiguration configuration = new DefaultHttpClientConfiguration()
        private final HttpClient client

        InventoryFetcher() {
            configuration.maxConcurrentRequests = 64
            client = HttpClient.create(null, configuration)
        }

        String fetch(String absoluteUrl) {
            client.toBlocking().retrieve(absoluteUrl)
        }

        @Override
        void close() {
            client.close()
        }
    }
    // end::limit[]

    @Requires(property = 'spec.name', value = 'ClientConcurrencyLimitSpec')
    @Controller('/inventory')
    static class InventoryController {
        @Get
        String inventory() {
            'available'
        }
    }
}

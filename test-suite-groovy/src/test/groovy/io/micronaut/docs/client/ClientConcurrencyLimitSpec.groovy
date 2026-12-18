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

        when:
        // tag::limit[]
        String inventoryUrl = "${server.URL}/inventory"
        def configuration = new DefaultHttpClientConfiguration()
        configuration.maxConcurrentRequests = 64
        def inventory = HttpClient.create(null, configuration).withCloseable { client ->
            client.toBlocking().retrieve(inventoryUrl)
        }
        // end::limit[]

        then:
        inventory == 'available'
        configuration.concurrencyLimiter.maxConcurrent == 64
        configuration.concurrencyLimiter.acquiredCount == 1

        cleanup:
        server?.close()
    }

    @Requires(property = 'spec.name', value = 'ClientConcurrencyLimitSpec')
    @Controller('/inventory')
    static class InventoryController {
        @Get
        String inventory() {
            'available'
        }
    }
}

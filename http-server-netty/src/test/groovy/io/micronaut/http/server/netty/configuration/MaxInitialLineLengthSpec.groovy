/*
 * Copyright 2017-2019 original authors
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
package io.micronaut.http.server.netty.configuration

import io.micronaut.context.ApplicationContext
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpStatus
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.runtime.server.EmbeddedServer
import spock.lang.Specification

class MaxInitialLineLengthSpec extends Specification {

    void "responds with 414 for a request target that exceeds the request line limit"() {
        given:
        def server = ApplicationContext.run(EmbeddedServer, [
                'micronaut.server.port'                         : -1,
                'micronaut.server.netty.max-initial-line-length': 128
        ])
        def client = server.applicationContext.createBean(HttpClient, server.URL)

        when:
        client.toBlocking().exchange(HttpRequest.GET('/?query=' + 'a' * 128), String)

        then:
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.REQUEST_URI_TOO_LONG

        cleanup:
        client?.close()
        server?.close()
    }
}

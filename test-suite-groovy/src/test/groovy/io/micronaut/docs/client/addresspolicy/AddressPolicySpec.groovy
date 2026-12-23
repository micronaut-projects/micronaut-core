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
package io.micronaut.docs.client.addresspolicy

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import io.micronaut.context.ApplicationContext
import io.micronaut.http.HttpStatus
import io.micronaut.http.client.DefaultHttpClientConfiguration
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.HttpClientAddressPolicy
import io.micronaut.http.client.LoadBalancer
import io.micronaut.http.client.exceptions.HttpClientException
import io.micronaut.http.exceptions.HttpStatusException
import spock.lang.Specification

import java.nio.charset.StandardCharsets
import java.time.Duration
import java.util.concurrent.atomic.AtomicInteger

class AddressPolicySpec extends Specification {
    private static final String LOOPBACK = 'http://127.0.0.1:1/'

    void 'a programmatic client refuses a loopback address'() {
        given:
        HttpClient client = client(new URL(LOOPBACK))

        when:
        client.toBlocking().retrieve('/')

        then:
        HttpClientException e = thrown()
        e.message.endsWith('The HTTP client address policy rejected the destination 127.0.0.1:1')

        cleanup:
        client.close()
    }

    void 'an injected client keeps the default settings and refuses a loopback address'() {
        given: 'a local server that would answer, so that only the policy can make the fetch fail'
        AtomicInteger requests = new AtomicInteger()
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.loopbackAddress, 0), 0)
        server.createContext('/') { HttpExchange exchange ->
            requests.incrementAndGet()
            byte[] body = 'ok'.getBytes(StandardCharsets.UTF_8)
            exchange.sendResponseHeaders(200, body.length)
            exchange.responseBody.write(body)
            exchange.close()
        }
        server.start()
        ApplicationContext context = ApplicationContext.run([
                'spec.name'                         : 'AddressPolicySpec',
                'micronaut.http.client.read-timeout': '42s',
        ])

        expect:
        context.getBean(ExternalHttpClientConfiguration).readTimeout.get() == Duration.ofSeconds(42)

        when:
        context.getBean(ExternalFetcher).fetch("http://127.0.0.1:${server.address.port}/")

        then:
        HttpStatusException e = thrown()
        e.status == HttpStatus.BAD_GATEWAY
        e.message == 'The URL could not be fetched'
        requests.get() == 0

        cleanup:
        context.close()
        server.stop(0)
    }

    void 'a client with the non-blocking resolver refuses localhost'() {
        given:
        ApplicationContext context = ApplicationContext.run(['spec.name': 'AddressPolicySpec'])
        DefaultHttpClientConfiguration configuration = new DefaultHttpClientConfiguration()
        configuration.addressPolicy = HttpClientAddressPolicy.publicAddresses()
        configuration.addressResolverGroupName = 'external-dns'
        HttpClient client = context.createBean(HttpClient, LoadBalancer.empty(), configuration)

        when:
        client.toBlocking().retrieve('http://localhost:1/')

        then:
        HttpClientException e = thrown()
        e.message.endsWith('The HTTP client address policy rejected the destination localhost:1')

        cleanup:
        client.close()
        context.close()
    }

    void 'a policy can add restrictions to the public preset'() {
        given:
        // tag::combined[]
        HttpClientAddressPolicy port443Only = { String host, int port, List<InetAddress> addresses ->
            if (port != 443) {
                throw new HttpClientException('Only port 443 is allowed') // <1>
            }
            HttpClientAddressPolicy.publicAddresses().validate(host, port, addresses) // <2>
        } as HttpClientAddressPolicy
        // end::combined[]
        List<InetAddress> publicAddress = [InetAddress.ofLiteral('8.8.8.8')]

        when:
        port443Only.validate('example.com', 443, publicAddress)

        then:
        noExceptionThrown()

        when:
        port443Only.validate('example.com', 80, publicAddress)

        then:
        thrown(HttpClientException)

        when:
        port443Only.validate('example.com', 443, [InetAddress.ofLiteral('10.0.0.1')])

        then:
        thrown(HttpClientException)
    }

    private static HttpClient client(URL url) {
        // tag::programmatic[]
        DefaultHttpClientConfiguration configuration = new DefaultHttpClientConfiguration()
        configuration.addressPolicy = HttpClientAddressPolicy.publicAddresses() // <1>
        HttpClient client = HttpClient.create(url, configuration)
        // end::programmatic[]
        return client
    }
}

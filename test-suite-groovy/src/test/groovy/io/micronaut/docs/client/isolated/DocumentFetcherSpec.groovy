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

import com.sun.net.httpserver.HttpServer
import io.micronaut.context.ApplicationContext
import io.micronaut.http.client.HttpClientRegistry
import spock.lang.AutoCleanup
import spock.lang.Shared
import spock.lang.Specification

import java.nio.charset.StandardCharsets

class DocumentFetcherSpec extends Specification {

    private static final byte[] DOCUMENT = 'the document'.getBytes(StandardCharsets.UTF_8)

    @Shared
    HttpServer server = startServer()

    @Shared
    @AutoCleanup
    ApplicationContext context = ApplicationContext.run()

    void cleanupSpec() {
        server.stop(0)
    }

    void 'fetches the document'() {
        given:
        TestServerFetcher fetcher = new TestServerFetcher(context.getBean(HttpClientRegistry), server.address.port)

        expect:
        fetcher.fetch(serverUrl('/document')) == DOCUMENT

        cleanup:
        fetcher.close()
    }

    void 'rejects a redirect without the URL in the message'() {
        given:
        TestServerFetcher fetcher = new TestServerFetcher(context.getBean(HttpClientRegistry), server.address.port)

        when:
        fetcher.fetch(serverUrl('/moved'))

        then:
        IllegalStateException e = thrown()
        e.message == 'Unexpected status 302'

        cleanup:
        fetcher.close()
    }

    void 'rejects #description before sending a request'() {
        given:
        URI url = urlFactory.call(this)

        when:
        context.getBean(DocumentFetcher).fetch(url)

        then:
        IllegalArgumentException e = thrown()
        !e.message.contains(url.toString())

        where:
        description             | urlFactory
        'plain http'            | { DocumentFetcherSpec spec -> spec.serverUrl('/document') }
        'another scheme'        | { DocumentFetcherSpec spec -> new URI('ftp', null, 'example.com', -1, '/document', null, null) }
        'a relative URL'        | { DocumentFetcherSpec spec -> new URI('/document') }
        'a URL without a host'  | { DocumentFetcherSpec spec -> new URI('https:document') }
        'a non-default port'    | { DocumentFetcherSpec spec -> new URI('https', null, 'example.com', 8443, '/document', null, null) }
    }

    URI serverUrl(String path) {
        new URI('http', null, server.address.address.hostAddress, server.address.port, path, null, null)
    }

    private static HttpServer startServer() {
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.loopbackAddress, 0), 0)
        server.createContext('/document') { exchange ->
            exchange.sendResponseHeaders(200, DOCUMENT.length)
            exchange.responseBody.withCloseable { it.write(DOCUMENT) }
        }
        server.createContext('/moved') { exchange ->
            exchange.responseHeaders.add('Location', '/document')
            exchange.sendResponseHeaders(302, -1)
            exchange.close()
        }
        server.start()
        server
    }

    /**
     * Lets the example reach the local plain HTTP test server, which its validation rejects.
     */
    private static class TestServerFetcher extends DocumentFetcher {
        private final int port

        TestServerFetcher(HttpClientRegistry<?> registry, int port) {
            super(registry)
            this.port = port
        }

        @Override
        protected void validate(URI documentUrl) {
            assert documentUrl.port == port
        }
    }
}

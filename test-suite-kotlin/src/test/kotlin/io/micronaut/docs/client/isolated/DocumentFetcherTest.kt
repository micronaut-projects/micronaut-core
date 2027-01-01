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
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URI

class DocumentFetcherTest {

    @Test
    fun fetchesTheDocument() {
        val fetcher = TestServerFetcher(context.getBean(HttpClientRegistry::class.java))
        try {
            assertArrayEquals(DOCUMENT, fetcher.fetch(serverUrl("/document")))
        } finally {
            fetcher.close()
        }
    }

    @Test
    fun rejectsARedirectWithoutTheUrlInTheMessage() {
        val fetcher = TestServerFetcher(context.getBean(HttpClientRegistry::class.java))
        try {
            val e = assertThrows<IllegalStateException> { fetcher.fetch(serverUrl("/moved")) }
            assertEquals("Unexpected status 302", e.message)
        } finally {
            fetcher.close()
        }
    }

    @Test
    fun rejectsDisallowedDestinationsBeforeSendingARequest() {
        val fetcher = context.getBean(DocumentFetcher::class.java)
        val disallowed = listOf(
            serverUrl("/document"), // plain http
            URI("ftp", null, "example.com", -1, "/document", null, null),
            URI("/document"), // relative
            URI("https:document"), // no host
            URI("https", null, "example.com", 8443, "/document", null, null),
        )
        for (url in disallowed) {
            val e = assertThrows<IllegalArgumentException> { fetcher.fetch(url) }
            assertFalse(e.message!!.contains(url.toString()), e.message)
        }
    }

    /**
     * Lets the example reach the local plain HTTP test server, which its validation rejects.
     */
    private class TestServerFetcher(registry: HttpClientRegistry<*>) : DocumentFetcher(registry) {
        override fun validate(documentUrl: URI) {
            assertEquals(server.address.port, documentUrl.port)
        }
    }

    companion object {
        private val DOCUMENT = "the document".toByteArray()

        private lateinit var server: HttpServer
        private lateinit var context: ApplicationContext

        @JvmStatic
        @BeforeAll
        fun start() {
            server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
            server.createContext("/document") { exchange ->
                exchange.sendResponseHeaders(200, DOCUMENT.size.toLong())
                exchange.responseBody.use { it.write(DOCUMENT) }
            }
            server.createContext("/moved") { exchange ->
                exchange.responseHeaders.add("Location", "/document")
                exchange.sendResponseHeaders(302, -1)
                exchange.close()
            }
            server.start()
            context = ApplicationContext.run()
        }

        @JvmStatic
        @AfterAll
        fun stop() {
            context.close()
            server.stop(0)
        }

        private fun serverUrl(path: String): URI =
            URI("http", null, server.address.address.hostAddress, server.address.port, path, null, null)
    }
}

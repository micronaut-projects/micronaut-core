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

import com.sun.net.httpserver.HttpServer
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldEndWith
import io.micronaut.context.ApplicationContext
import io.micronaut.http.HttpStatus
import io.micronaut.http.client.DefaultHttpClientConfiguration
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.HttpClientAddressPolicy
import io.micronaut.http.client.LoadBalancer
import io.micronaut.http.client.exceptions.HttpClientException
import io.micronaut.http.exceptions.HttpStatusException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URI
import java.net.URL
import java.time.Duration
import java.util.concurrent.atomic.AtomicInteger

class AddressPolicySpec : StringSpec() {

    init {
        "a programmatic client refuses a loopback address" {
            client(URI.create(LOOPBACK).toURL()).use {
                val e = shouldThrow<HttpClientException> { it.toBlocking().retrieve("/") }
                e.message!! shouldEndWith "The HTTP client address policy rejected the destination 127.0.0.1:1"
            }
        }

        "an injected client keeps the default settings and refuses a loopback address" {
            // a local server that would answer: only the policy can make the fetch fail
            val requests = AtomicInteger()
            val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
            server.createContext("/") { exchange ->
                requests.incrementAndGet()
                val body = "ok".toByteArray()
                exchange.sendResponseHeaders(200, body.size.toLong())
                exchange.responseBody.write(body)
                exchange.close()
            }
            server.start()
            try {
                ApplicationContext.run(mapOf(
                    "spec.name" to "AddressPolicySpec",
                    "micronaut.http.client.read-timeout" to "42s"
                )).use { context ->
                    context.getBean(ExternalHttpClientConfiguration::class.java).readTimeout.get() shouldBe Duration.ofSeconds(42)
                    val url = "http://127.0.0.1:${server.address.port}/"
                    val e = shouldThrow<HttpStatusException> { context.getBean(ExternalFetcher::class.java).fetch(url) }
                    e.status shouldBe HttpStatus.BAD_GATEWAY
                    e.message shouldBe "The URL could not be fetched"
                    requests.get() shouldBe 0
                }
            } finally {
                server.stop(0)
            }
        }

        "a client with the non-blocking resolver refuses localhost" {
            ApplicationContext.run(mapOf("spec.name" to "AddressPolicySpec")).use { context ->
                val configuration = DefaultHttpClientConfiguration()
                configuration.addressPolicy = HttpClientAddressPolicy.publicAddresses()
                configuration.addressResolverGroupName = "external-dns"
                context.createBean(HttpClient::class.java, LoadBalancer.empty(), configuration).use { client ->
                    val e = shouldThrow<HttpClientException> { client.toBlocking().retrieve("http://localhost:1/") }
                    e.message!! shouldEndWith "The HTTP client address policy rejected the destination localhost:1"
                }
            }
        }

        "a policy can add restrictions to the public preset" {
            // tag::combined[]
            val port443Only = HttpClientAddressPolicy { host, port, addresses ->
                if (port != 443) {
                    throw HttpClientException("Only port 443 is allowed") // <1>
                }
                HttpClientAddressPolicy.publicAddresses().validate(host, port, addresses) // <2>
            }
            // end::combined[]
            val publicAddress = listOf(InetAddress.ofLiteral("8.8.8.8"))
            port443Only.validate("example.com", 443, publicAddress)
            shouldThrow<HttpClientException> { port443Only.validate("example.com", 80, publicAddress) }
            shouldThrow<HttpClientException> { port443Only.validate("example.com", 443, listOf(InetAddress.ofLiteral("10.0.0.1"))) }
        }
    }

    private fun client(url: URL): HttpClient {
        // tag::programmatic[]
        val configuration = DefaultHttpClientConfiguration()
        configuration.addressPolicy = HttpClientAddressPolicy.publicAddresses() // <1>
        val client = HttpClient.create(url, configuration)
        // end::programmatic[]
        return client
    }

    private companion object {
        const val LOOPBACK = "http://127.0.0.1:1/"
    }
}

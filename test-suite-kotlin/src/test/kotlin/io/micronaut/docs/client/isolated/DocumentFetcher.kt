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
import io.micronaut.http.client.DefaultHttpClientConfiguration
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.HttpClientRegistry
import jakarta.annotation.PreDestroy
import jakarta.inject.Singleton
import java.net.URI
import java.time.Duration
// end::imports[]

// tag::class[]
@Singleton
open class DocumentFetcher(registry: HttpClientRegistry<*>) {
    private val client: HttpClient = registry.createIsolatedClient(
        DefaultHttpClientConfiguration().apply {
            maxContentLength = 64 * 1024
            setRequestTimeout(Duration.ofSeconds(10)) // <1>
        }
    )

    fun fetch(documentUrl: URI): ByteArray? {
        validate(documentUrl) // <2>
        val response = client.toBlocking().exchange(HttpRequest.GET<Any>(documentUrl), ByteArray::class.java)
        check(response.code() == 200) { // <3>
            "Unexpected status ${response.code()}" // no URL: it may carry credentials
        }
        return response.body()
    }

    protected open fun validate(documentUrl: URI) {
        require("https".equals(documentUrl.scheme, ignoreCase = true) && documentUrl.host != null) {
            "Only absolute https URLs with a host are allowed"
        }
        require(documentUrl.port == -1 || documentUrl.port == 443) {
            "Only the default https port is allowed"
        }
    }

    @PreDestroy
    fun close() { // <4>
        client.close()
    }
}
// end::class[]

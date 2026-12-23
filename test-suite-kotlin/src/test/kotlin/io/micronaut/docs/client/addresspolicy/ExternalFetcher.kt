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

import io.micronaut.context.annotation.Requires
import io.micronaut.http.HttpStatus
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.annotation.Client
import io.micronaut.http.client.exceptions.HttpClientException
import io.micronaut.http.exceptions.HttpStatusException
import jakarta.inject.Singleton
import org.slf4j.LoggerFactory
import java.net.URI

@Requires(property = "spec.name", value = "AddressPolicySpec")
// tag::clazz[]
@Singleton
class ExternalFetcher(
    @Client(configuration = ExternalHttpClientConfiguration::class) private val httpClient: HttpClient // <1>
) {
    fun fetch(url: String): String =
        try {
            httpClient.toBlocking().retrieve(url)
        } catch (e: HttpClientException) {
            LOG.warn("Fetching a URL from {} failed with {}", URI.create(url).host, e.javaClass.simpleName) // <2>
            throw HttpStatusException(HttpStatus.BAD_GATEWAY, "The URL could not be fetched")
        }

    private companion object {
        val LOG = LoggerFactory.getLogger(ExternalFetcher::class.java)
    }
}
// end::clazz[]

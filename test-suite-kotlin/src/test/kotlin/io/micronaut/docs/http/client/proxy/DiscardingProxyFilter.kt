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
package io.micronaut.docs.http.client.proxy

import io.micronaut.context.annotation.Requires
import io.micronaut.core.util.StringUtils
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import io.micronaut.http.HttpStatus
import io.micronaut.http.MutableHttpResponse
import io.micronaut.http.annotation.Filter
import io.micronaut.http.client.ProxyHttpClient
import io.micronaut.http.filter.HttpServerFilter
import io.micronaut.http.filter.ServerFilterChain
import io.micronaut.http.uri.UriBuilder
import io.micronaut.runtime.server.EmbeddedServer
import org.reactivestreams.Publisher
import reactor.core.publisher.Flux

/**
 * Proxies the requests under `/gateway` to `/upstream` and answers anything but a `2xx` upstream
 * response itself, discarding the upstream response.
 */
@Requires(property = "spec.name", value = "DiscardingProxyFilterSpec")
@Filter("/gateway/**")
class DiscardingProxyFilter(
    private val proxyHttpClient: ProxyHttpClient,
    private val embeddedServer: EmbeddedServer
) : HttpServerFilter {

    override fun doFilter(request: HttpRequest<*>, chain: ServerFilterChain): Publisher<MutableHttpResponse<*>> {
        val upstreamRequest = request.mutate()
            .uri { b: UriBuilder ->
                b.apply {
                    scheme("http")
                    host(embeddedServer.host)
                    port(embeddedServer.port)
                    replacePath(StringUtils.prependUri("/upstream", request.path.substring("/gateway".length)))
                }
            }
        // tag::discard[]
        return Flux.from(proxyHttpClient.proxy(upstreamRequest))
            .map<MutableHttpResponse<*>> { upstream ->
                val code = upstream.code() // <1>
                if (code in 200..299) {
                    upstream // <2>
                } else {
                    proxyHttpClient.discard(upstream) // <3>
                    HttpResponse.status<Any>(HttpStatus.BAD_GATEWAY) // <4>
                }
            }
        // end::discard[]
    }
}

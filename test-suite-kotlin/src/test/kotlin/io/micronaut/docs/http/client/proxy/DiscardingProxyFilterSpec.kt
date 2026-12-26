package io.micronaut.docs.http.client.proxy

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Requires
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import io.micronaut.http.HttpStatus
import io.micronaut.http.MediaType
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Get
import io.micronaut.http.annotation.Produces
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.runtime.server.EmbeddedServer
import reactor.core.publisher.Flux
import java.time.Duration

/**
 * The guide example of a filter that discards an upstream response it does not relay: it frees
 * the single pooled upstream connection, also for a status code [HttpStatus] does not know.
 */
class DiscardingProxyFilterSpec : StringSpec() {

    val server = autoClose(
        ApplicationContext.run(
            EmbeddedServer::class.java, mapOf(
                "spec.name" to "DiscardingProxyFilterSpec",
                "micronaut.http.client.pool.enabled" to true,
                // one connection: an upstream response that is not discarded keeps it busy
                "micronaut.http.client.pool.max-concurrent-http1-connections" to 1,
                "micronaut.http.client.pool.acquire-timeout" to "3s",
                "micronaut.http.client.read-timeout" to "30s"
            )
        )
    )

    val client = autoClose(server.applicationContext.createBean(HttpClient::class.java, server.url))

    init {
        "a 2xx upstream response is relayed" {
            client.toBlocking().retrieve("/gateway/ok") shouldBe "ok"
        }

        "a non-2xx upstream response is discarded and answered with 502" {
            for (code in listOf(500, 520)) {
                val e = shouldThrow<HttpClientResponseException> {
                    client.toBlocking().exchange<Any, Any>(HttpRequest.GET("/gateway/status/$code"))
                }
                e.status shouldBe HttpStatus.BAD_GATEWAY
                // the discarded response freed the single pooled upstream connection
                client.toBlocking().retrieve("/gateway/ok") shouldBe "ok"
            }
        }
    }

    @Requires(property = "spec.name", value = "DiscardingProxyFilterSpec")
    @Controller("/upstream")
    class UpstreamController {
        @Get("/ok")
        fun ok() = "ok"

        @Get("/status/{code}")
        @Produces(MediaType.APPLICATION_OCTET_STREAM)
        fun status(code: Int): HttpResponse<Flux<ByteArray>> {
            val chunk = ByteArray(CHUNK_SIZE)
            return HttpResponse.ok(Flux.range(0, CHUNKS).map { chunk }.delayElements(Duration.ofMillis(5))).status(code, "Upstream Error")
        }
    }

    companion object {
        const val CHUNKS = 64
        const val CHUNK_SIZE = 64 * 1024
    }
}

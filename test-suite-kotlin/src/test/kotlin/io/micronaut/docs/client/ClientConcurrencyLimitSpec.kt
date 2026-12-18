package io.micronaut.docs.client

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Requires
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Get
import io.micronaut.http.client.DefaultHttpClientConfiguration
import io.micronaut.http.client.HttpClient
import io.micronaut.runtime.server.EmbeddedServer

class ClientConcurrencyLimitSpec : StringSpec({
    "request uses configured limit" {
        ApplicationContext.run(EmbeddedServer::class.java, mapOf("spec.name" to "ClientConcurrencyLimitSpec")).use { server ->
            InventoryFetcher().use { fetcher ->
                val inventoryUrl = "${server.url}/inventory"
                fetcher.fetch(inventoryUrl) shouldBe "available"
                fetcher.fetch(inventoryUrl) shouldBe "available"
                // another client of the same configuration shares its permits
                HttpClient.create(null, fetcher.configuration).use { other ->
                    other.toBlocking().retrieve(inventoryUrl) shouldBe "available"
                }
                val limiter = requireNotNull(fetcher.configuration.concurrencyLimiter)
                limiter.maxConcurrent shouldBe 64
                limiter.acquiredCount shouldBe 3L
            }
        }
    }
})

// tag::limit[]
class InventoryFetcher : AutoCloseable {
    // keep one configuration: the clients created from it share its 64 permits
    val configuration = DefaultHttpClientConfiguration().apply { maxConcurrentRequests = 64 }
    private val client = HttpClient.create(null, configuration)

    fun fetch(absoluteUrl: String): String = client.toBlocking().retrieve(absoluteUrl)

    override fun close() = client.close()
}
// end::limit[]

@Requires(property = "spec.name", value = "ClientConcurrencyLimitSpec")
@Controller("/inventory")
class InventoryController {
    @Get
    fun inventory() = "available"
}

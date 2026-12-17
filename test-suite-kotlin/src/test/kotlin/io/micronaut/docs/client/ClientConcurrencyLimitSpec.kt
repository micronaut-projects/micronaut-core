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
            val inventoryUrl = "${server.url}/inventory"
            // tag::limit[]
            val configuration = DefaultHttpClientConfiguration()
            configuration.maxConcurrentRequests = 64
            val inventory = HttpClient.create(null, configuration).use { client ->
                client.toBlocking().retrieve(inventoryUrl)
            }
            // end::limit[]
            inventory shouldBe "available"
            val limiter = requireNotNull(configuration.concurrencyLimiter)
            limiter.maxConcurrent shouldBe 64
            limiter.acquiredCount shouldBe 1L
        }
    }
})

@Requires(property = "spec.name", value = "ClientConcurrencyLimitSpec")
@Controller("/inventory")
class InventoryController {
    @Get
    fun inventory() = "available"
}

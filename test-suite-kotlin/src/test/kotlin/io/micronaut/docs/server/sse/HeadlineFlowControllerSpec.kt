package io.micronaut.docs.server.sse

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldStartWith
import io.micronaut.context.ApplicationContext
import io.micronaut.http.HttpRequest
import io.micronaut.http.MediaType
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.sse.SseClient
import io.micronaut.runtime.server.EmbeddedServer
import reactor.core.publisher.Flux
import java.time.Duration

class HeadlineFlowControllerSpec : StringSpec() {

    val embeddedServer = autoClose(
        ApplicationContext.run(EmbeddedServer::class.java, mapOf("spec.name" to "HeadlineFlowControllerSpec"))
    )

    val client = autoClose(
        embeddedServer.applicationContext.createBean(HttpClient::class.java, embeddedServer.url)
    )

    val sseClient = embeddedServer.applicationContext.createBean(SseClient::class.java, embeddedServer.url)

    init {
        "each element of a Flow is sent as a server sent event" {
            val events = Flux.from(
                sseClient.eventStream(HttpRequest.GET<Any>("/headlines/flow"), Headline::class.java)
            ).collectList().block(Duration.ofSeconds(10))!!

            events.map { it.data!!.title } shouldBe listOf("Micronaut 1.0 Released", "Micronaut 2.0 Released")
            events.map { it.data!!.description } shouldBe listOf("Come and get it", "Come and get it")
        }

        "the response contains the events and not the Flow" {
            val request = HttpRequest.GET<Any>("/headlines/flow").accept(MediaType.TEXT_EVENT_STREAM_TYPE)
            val response = client.toBlocking().exchange(request, String::class.java)

            response.contentType.get().name shouldBe MediaType.TEXT_EVENT_STREAM
            val lines = response.body()!!.lines().filter { it.isNotEmpty() }
            lines.size shouldBe 2
            lines[0] shouldStartWith "data: {"
            lines[0] shouldContain "\"title\":\"Micronaut 1.0 Released\""
            lines[1] shouldStartWith "data: {"
            lines[1] shouldContain "\"title\":\"Micronaut 2.0 Released\""
        }
    }
}

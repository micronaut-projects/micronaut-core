package io.micronaut.docs.basics

import io.kotest.matchers.shouldBe
import io.kotest.core.spec.style.StringSpec
import io.micronaut.context.ApplicationContext
import io.micronaut.core.type.Argument
import io.micronaut.http.HttpRequest.POST
import io.micronaut.http.HttpStatus
import io.micronaut.http.MediaType
import io.micronaut.http.client.HttpClient
import io.micronaut.json.JsonMapper
import io.micronaut.runtime.server.EmbeddedServer
import reactor.core.publisher.Flux

class BookControllerSpec: StringSpec() {

    val embeddedServer = autoClose(
        ApplicationContext.run(EmbeddedServer::class.java)
    )

    val client = autoClose(
        embeddedServer.applicationContext.createBean(HttpClient::class.java, embeddedServer.url)
    )

    init {
        "test post with uri template" {
            // tag::posturitemplate[]
            val call = client.exchange(
                    POST("/amazon/book/{title}", Book("The Stand")),
                    Book::class.java
            )
            // end::posturitemplate[]

            val response = Flux.from(call).blockFirst()
            val message = response!!.getBody(Book::class.java) // <2>
            // check the status
            response.status shouldBe HttpStatus.CREATED // <3>
            // check the body
            message.isPresent shouldBe true
            message.get().title shouldBe "The Stand"
        }

        "test post with form data" {
            // tag::postform[]
            val call = client.exchange(
                    POST("/amazon/book/{title}", Book("The Stand"))
                            .contentType(MediaType.APPLICATION_FORM_URLENCODED),
                    Book::class.java
            )
            // end::postform[]

            val response = Flux.from(call).blockFirst()
            val message = response!!.getBody(Book::class.java) // <2>
            // check the status
            response.status shouldBe HttpStatus.CREATED // <3>
            // check the body
            message.isPresent shouldBe true
            message.get().title shouldBe "The Stand"
        }

        "test post form data uses the property names" {
            val form = client.toBlocking().retrieve(
                    POST("/amazon/review", BookReview("The Stand", 5))
                            .contentType(MediaType.APPLICATION_FORM_URLENCODED))

            form.split("&").sorted() shouldBe listOf("rating=5", "title=The+Stand")
        }

        "test post form data with Jackson annotations" {
            val jsonMapper = embeddedServer.applicationContext.getBean(JsonMapper::class.java)

            // tag::postformjackson[]
            val fields = jsonMapper.readValueFromTree(
                    jsonMapper.writeValueToTree(BookReview("The Stand", 5)), // <1>
                    Argument.mapOf(String::class.java, Any::class.java))!! // <2>

            val call = client.retrieve(
                    POST("/amazon/review", fields) // <3>
                            .contentType(MediaType.APPLICATION_FORM_URLENCODED)
            )
            // end::postformjackson[]

            Flux.from(call).blockFirst()!!.split("&").sorted() shouldBe listOf("book_title=The+Stand", "rating=5")
        }
    }
}

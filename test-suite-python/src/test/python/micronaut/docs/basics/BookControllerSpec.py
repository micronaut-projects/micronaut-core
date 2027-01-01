from typing import Annotated

import java
from jakarta.inject import Inject
from micronaut.core.type import Argument
from micronaut.http import HttpRequest, HttpStatus, MediaType
from micronaut.http.client import HttpClient
from micronaut.http.client.annotation import Client
from micronaut.json import JsonMapper
from micronaut.test.extensions.junit5.annotation import MicronautTest
from org.junit.jupiter.api import Test

from .Book import Book
from .BookReview import BookReview

Flux = java.type("reactor.core.publisher.Flux")
Object = java.type("java.lang.Object")
String = java.type("java.lang.String")


@MicronautTest
class BookControllerSpec:
    client: Annotated[HttpClient, Inject, Client("/")]
    json_mapper: Annotated[JsonMapper, Inject]

    @Test
    def testPostWithURITemplate(self):
        # tag::posturitemplate[]
        call = Flux.from_(
            self.client.exchange(
                HttpRequest.POST("/amazon/book/{title}", Book("The Stand")),
                Book,
            )
        )
        # end::posturitemplate[]

        response = call.blockFirst()
        message = response.getBody(Book)  # <2>
        assert HttpStatus.CREATED == response.getStatus(), f"status={response.getStatus()}, body={message}"  # <3>
        assert message.isPresent()
        assert "The Stand" == message.get().title

    @Test
    def testPostFormData(self):
        # tag::postform[]
        call = Flux.from_(
            self.client.exchange(
                HttpRequest.POST("/amazon/book/{title}", Book("The Stand"))
                .contentType(MediaType.APPLICATION_FORM_URLENCODED),
                Book,
            )
        )
        # end::postform[]

        response = call.blockFirst()
        message = response.getBody(Book)  # <2>
        assert HttpStatus.CREATED == response.getStatus(), f"status={response.getStatus()}, body={message}"  # <3>
        assert message.isPresent()
        assert "The Stand" == message.get().title

    @Test
    def testPostFormDataUsesThePropertyNames(self):
        form = self.client.toBlocking().retrieve(
            HttpRequest.POST("/amazon/review", BookReview("The Stand", 5))
            .contentType(MediaType.APPLICATION_FORM_URLENCODED)
        )

        assert ["rating=5", "title=The+Stand"] == sorted(form.split("&")), f"form={form}"

    @Test
    def testPostFormDataWithJacksonAnnotations(self):
        # tag::postformjackson[]
        fields = self.json_mapper.readValueFromTree(
            self.json_mapper.writeValueToTree(BookReview("The Stand", 5)),  # <1>
            Argument.mapOf(String, Object),  # <2>
        )

        call = Flux.from_(
            self.client.retrieve(
                HttpRequest.POST("/amazon/review", fields)  # <3>
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
            )
        )
        # end::postformjackson[]

        form = call.blockFirst()
        assert ["book_title=The+Stand", "rating=5"] == sorted(form.split("&")), f"form={form}"

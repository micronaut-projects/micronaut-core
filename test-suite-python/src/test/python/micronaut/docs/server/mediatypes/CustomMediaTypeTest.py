from typing import Annotated

import java
from jakarta.inject import Inject
from micronaut.context.annotation import Property
from micronaut.core.type import Argument
from micronaut.http import HttpResponse, MediaType
from micronaut.http.client import HttpClient
from micronaut.http.client.annotation import Client
from micronaut.http.client.exceptions import HttpClientResponseException
from micronaut.test.extensions.junit5.annotation import MicronautTest
from org.junit.jupiter.api import Test

from .Book import Book
from .BookClient import BookClient
from .YamlMessageHandler import YamlMessageHandler

ByteArrayInputStream = java.type("java.io.ByteArrayInputStream")
ByteArrayOutputStream = java.type("java.io.ByteArrayOutputStream")
HttpRequest = java.type("io.micronaut.http.HttpRequest")
String = java.type("java.lang.String")


@Property(name="spec.name", value="CustomMediaTypeTest")
@MicronautTest
class CustomMediaTypeTest:
    book_client: Annotated[BookClient, Inject]
    handler: Annotated[YamlMessageHandler, Inject]
    client: Annotated[HttpClient, Inject, Client("/")]

    @Test
    def test_the_declarative_client_writes_and_reads_yaml(self):
        saved = self.book_client.save(Book("The Stand", 1000))

        assert saved.title == "The Stand"
        assert saved.pages == 1000

    @Test
    def test_the_server_reads_and_writes_yaml(self):
        response = self.client.toBlocking().exchange(
            HttpRequest.POST("/books", "title: The Stand\npages: 1000\n")
            .contentType(MediaType.APPLICATION_YAML_TYPE)
            .accept(MediaType.APPLICATION_YAML_TYPE),
            String,
        )

        assert str(response.getContentType().get()) == MediaType.APPLICATION_YAML
        assert response.body() == "---\ntitle: \"The Stand\"\npages: 1000\n"

    @Test
    def test_invalid_yaml_is_a_bad_request(self):
        try:
            self.client.toBlocking().exchange(
                HttpRequest.POST("/books", "title: [\n").contentType(MediaType.APPLICATION_YAML_TYPE)
            )
            assert False
        except HttpClientResponseException as e:
            assert e.getStatus().getCode() == 400

    @Test
    def test_a_field_that_cannot_be_bound_is_a_bad_request(self):
        try:
            self.client.toBlocking().exchange(
                HttpRequest.POST("/books", "pages: many\n").contentType(MediaType.APPLICATION_YAML_TYPE)
            )
            assert False
        except HttpClientResponseException as e:
            assert e.getStatus().getCode() == 400

    @Test
    def test_the_handler_reads_and_writes_streams(self):
        book = Argument.of(Book)
        output = ByteArrayOutputStream()

        self.handler.writeTo(book, MediaType.APPLICATION_YAML_TYPE, Book("It", 1138), HttpResponse.ok().getHeaders(),
                             output)
        assert output.toString("UTF-8") == "---\ntitle: \"It\"\npages: 1138\n"

        read = self.handler.read(book, MediaType.APPLICATION_YAML_TYPE, HttpResponse.ok().getHeaders(),
                                 ByteArrayInputStream(output.toByteArray()))
        assert read.title == "It"
        assert read.pages == 1138

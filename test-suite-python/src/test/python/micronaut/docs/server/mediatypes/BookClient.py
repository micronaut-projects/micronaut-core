from micronaut.context.annotation import Requires

# tag::imports[]
from abc import ABC, abstractmethod
from typing import Annotated

from micronaut.http import MediaType
from micronaut.http.annotation import Body, Consumes, Post, Produces
from micronaut.http.client.annotation import Client

from .Book import Book
# end::imports[]


@Requires(property="spec.name", value="CustomMediaTypeTest")
# tag::clazz[]
@Client("/books")
class BookClient(ABC):

    @Post
    @Produces(MediaType.APPLICATION_YAML)  # <1>
    @Consumes(MediaType.APPLICATION_YAML)  # <2>
    @abstractmethod
    def save(self, book: Annotated[Book, Body]) -> Book:
        ...
# end::clazz[]

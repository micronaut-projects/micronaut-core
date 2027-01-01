from micronaut.context.annotation import Requires

# tag::imports[]
from typing import Annotated

from micronaut.http import MediaType
from micronaut.http.annotation import Body, Consumes, Controller, Post, Produces

from .Book import Book
# end::imports[]


@Requires(property="spec.name", value="CustomMediaTypeTest")
# tag::clazz[]
@Controller("/books")
class BookController:

    @Post
    @Consumes(MediaType.APPLICATION_YAML)  # <1>
    @Produces(MediaType.APPLICATION_YAML)  # <2>
    def save(self, book: Annotated[Book, Body]) -> Book:
        return book
# end::clazz[]

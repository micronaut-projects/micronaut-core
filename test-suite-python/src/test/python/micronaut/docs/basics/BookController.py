from typing import Annotated

from micronaut.http import HttpStatus, MediaType
from micronaut.http.annotation import Body, Controller, Post, Status

from .Book import Book


@Controller("/amazon")
class BookController:

    @Status(HttpStatus.CREATED)
    @Post(
        value="/book/{title}",
        consumes=[MediaType.APPLICATION_JSON, MediaType.APPLICATION_FORM_URLENCODED],
    )
    def save(self, title: str) -> Book:
        return Book(title)

    @Post(
        value="/review",
        consumes=MediaType.APPLICATION_FORM_URLENCODED,
        produces=MediaType.TEXT_PLAIN,
    )
    def review(self, form: Annotated[str, Body]) -> str:
        return form

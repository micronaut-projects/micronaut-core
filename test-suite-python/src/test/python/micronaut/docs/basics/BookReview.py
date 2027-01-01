# tag::class[]
from dataclasses import dataclass
from typing import Annotated

from com.fasterxml.jackson.annotation import JsonProperty
from micronaut.core.annotation import AllowsReflection, Introspected


@AllowsReflection  # lets Jackson Databind read @JsonProperty
@Introspected
@dataclass
class BookReview:
    title: Annotated[str, JsonProperty("book_title")]
    rating: int
# end::class[]

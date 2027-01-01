from typing import Annotated

from jakarta.inject import Inject
from micronaut.context.annotation import Property
from micronaut.http.client import HttpClient
from micronaut.http.client.annotation import Client
from micronaut.test.extensions.junit5.annotation import MicronautTest
from org.junit.jupiter.api import Test


@Property(name="spec.name", value="PythonBlockingStreamingSpec")
@MicronautTest
class PythonBlockingStreamingSpec:
    client: Annotated[HttpClient, Inject, Client("/")]

    @Test
    def the_streams_of_a_blocking_controller_have_the_loop_of_the_event_loop(self):
        http = self.client.toBlocking()
        generated = http.retrieve("/blocking-streams/generator")
        assert generated == "generated", generated
        published = http.retrieve("/blocking-streams/publisher")
        assert published == "published", published

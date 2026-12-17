from typing import Annotated

from jakarta.inject import Inject
from micronaut.context.annotation import Property, Requires
from micronaut.http.annotation import Controller, Get
from micronaut.http.client import DefaultHttpClientConfiguration, HttpClient
from micronaut.runtime.server import EmbeddedServer
from micronaut.test.extensions.junit5.annotation import MicronautTest
from org.junit.jupiter.api import Test


@Requires(property="spec.name", value="ClientConcurrencyLimitSpec")
@Controller("/inventory")
class InventoryController:
    @Get
    def inventory(self) -> str:
        return "available"


@Property(name="spec.name", value="ClientConcurrencyLimitSpec")
@MicronautTest
class ClientConcurrencyLimitSpec:
    server: Annotated[EmbeddedServer, Inject]

    @Test
    def requestUsesConfiguredLimit(self) -> None:
        inventory_url = str(self.server.getURL()) + "/inventory"
        # tag::limit[]
        configuration = DefaultHttpClientConfiguration()
        configuration.setMaxConcurrentRequests(64)
        client = HttpClient.create(None, configuration)
        try:
            inventory = client.toBlocking().retrieve(inventory_url)
        finally:
            client.close()
        # end::limit[]
        assert inventory == "available"
        limiter = configuration.getConcurrencyLimiter()
        assert limiter.getMaxConcurrent() == 64
        assert limiter.getAcquiredCount() == 1

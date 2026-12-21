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


# tag::limit[]
class InventoryFetcher:
    def __init__(self) -> None:
        # keep one configuration: the clients created from it share its 64 permits
        self.configuration = DefaultHttpClientConfiguration()
        self.configuration.setMaxConcurrentRequests(64)
        self.client = HttpClient.create(None, self.configuration)

    def fetch(self, absolute_url: str) -> str:
        return self.client.toBlocking().retrieve(absolute_url)

    def close(self) -> None:
        self.client.close()
# end::limit[]


@Property(name="spec.name", value="ClientConcurrencyLimitSpec")
@MicronautTest
class ClientConcurrencyLimitSpec:
    server: Annotated[EmbeddedServer, Inject]

    @Test
    def requestUsesConfiguredLimit(self) -> None:
        inventory_url = str(self.server.getURL()) + "/inventory"
        fetcher = InventoryFetcher()
        try:
            assert fetcher.fetch(inventory_url) == "available"
            assert fetcher.fetch(inventory_url) == "available"
            # another client of the same configuration shares its permits
            other = HttpClient.create(None, fetcher.configuration)
            try:
                assert other.toBlocking().retrieve(inventory_url) == "available"
            finally:
                other.close()
        finally:
            fetcher.close()
        limiter = fetcher.configuration.getConcurrencyLimiter()
        assert limiter.getMaxConcurrent() == 64
        assert limiter.getAcquiredCount() == 3

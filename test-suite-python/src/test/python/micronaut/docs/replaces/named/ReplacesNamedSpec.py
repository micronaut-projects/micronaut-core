from typing import Annotated
from org.junit.jupiter.api import Test
from micronaut.context import ApplicationContext
from micronaut.test.extensions.junit5.annotation import MicronautTest
from jakarta.inject import Inject, Named
from .LibraryRateLimitFactory import RateLimit

@MicronautTest(transactional = False)
class ReplacesNamedSpec:
    context : Annotated[ApplicationContext, Inject] = None
    default_limit : Annotated[RateLimit, Inject] = None
    search_limit : Annotated[RateLimit, Inject, Named("search")] = None

    @Test
    def test_replacing_one_factory_keeps_the_named_bean(self):
        assert self.default_limit.permits == 50
        assert self.search_limit.permits == 100
        assert sorted(limit.permits for limit in self.context.getBeansOfType(RateLimit)) == [50, 100]

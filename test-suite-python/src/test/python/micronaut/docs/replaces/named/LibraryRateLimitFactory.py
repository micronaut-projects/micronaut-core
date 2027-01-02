from dataclasses import dataclass
from micronaut.context.annotation import Factory
from jakarta.inject import Singleton

@dataclass
class RateLimit:
    permits : int

# tag::class[]
@Factory
class LibraryRateLimitFactory:
    @Singleton
    def default_limit(self) -> RateLimit:
        return RateLimit(10)
# end::class[]

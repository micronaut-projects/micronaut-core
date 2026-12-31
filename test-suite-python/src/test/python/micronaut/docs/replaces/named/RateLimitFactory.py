from .LibraryRateLimitFactory import LibraryRateLimitFactory, RateLimit
from micronaut.context.annotation import Factory, Primary, Replaces
from jakarta.inject import Named, Singleton

# tag::class[]
@Factory
class RateLimitFactory:
    @Singleton
    @Named("search")
    def search_limit(self) -> RateLimit: # <1>
        return RateLimit(100)

    @Singleton
    @Primary # <2>
    @Replaces(value = RateLimit, factory = LibraryRateLimitFactory) # <3>
    def default_limit(self) -> RateLimit:
        return RateLimit(50)
# end::class[]

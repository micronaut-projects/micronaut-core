from typing import AsyncIterator

import asyncio
import java
from micronaut.context.annotation import Requires
from micronaut.core.annotation import Blocking
from micronaut.http import MediaType
from micronaut.http.annotation import Controller, Get
from micronaut_asyncio import as_publisher

Publisher = java.type("org.reactivestreams.Publisher")


@Requires(property="spec.name", value="PythonBlockingStreamingSpec")
@Blocking
@Controller("/blocking-streams")
class BlockingStreamController:

    @Get(value="/generator", produces=MediaType.TEXT_PLAIN)
    async def generator(self) -> AsyncIterator[str]:
        await asyncio.sleep(0)
        yield "generated"

    @Get(value="/publisher", produces=MediaType.TEXT_PLAIN)
    def publisher(self) -> Publisher[str]:
        async def generate():
            await asyncio.sleep(0)
            yield "published"

        return as_publisher(generate)

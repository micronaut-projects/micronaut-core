package io.micronaut.docs.server.sse

import io.micronaut.context.annotation.Requires
// tag::imports[]
import io.micronaut.http.MediaType
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Get
import io.micronaut.http.sse.Event
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
// end::imports[]

@Requires(property = "spec.name", value = "HeadlineFlowControllerSpec")
// tag::class[]
@Controller("/headlines/flow")
class HeadlineFlowController {

    @Get(produces = [MediaType.TEXT_EVENT_STREAM]) // <1>
    fun index(): Flow<Event<Headline>> = flow { // <2>
        for (version in listOf("1.0", "2.0")) {
            emit(Event.of(Headline("Micronaut $version Released", "Come and get it"))) // <3>
            delay(100) // <4>
        }
    }
}
// end::class[]

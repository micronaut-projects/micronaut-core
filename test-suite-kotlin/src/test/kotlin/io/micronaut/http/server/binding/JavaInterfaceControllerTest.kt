package io.micronaut.http.server.binding

import io.micronaut.context.annotation.Property
import io.micronaut.context.annotation.Requires
import io.micronaut.http.HttpRequest
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Get
import io.micronaut.http.annotation.RequestFilter
import io.micronaut.http.annotation.ServerFilter
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.annotation.Client
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import jakarta.inject.Inject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * A Kotlin controller whose endpoints and parameter bindings are declared on a Java interface.
 */
@MicronautTest
@Property(name = "spec.name", value = "JavaInterfaceControllerTest")
class JavaInterfaceControllerTest {

    @Inject
    @field:Client("/java-api")
    lateinit var client: HttpClient

    @Test
    fun routeIsInherited() {
        assertEquals("q", client.toBlocking().retrieve("/query?query=q"))
    }

    @Test
    fun requestAttributeIsInherited() {
        assertEquals(
            "q from filter",
            client.toBlocking().retrieve(HttpRequest.POST("/attribute?query=q", ""))
        )
    }

    @Test
    fun ownRouteWorks() {
        assertEquals("own", client.toBlocking().retrieve("/own"))
    }

    @Requires(property = "spec.name", value = "JavaInterfaceControllerTest")
    @Controller
    class JavaApiController : JavaAttributeApi {

        override fun query(value: String) = value

        override fun attribute(value: String, attribute: String) = "$value $attribute"

        @Get("/java-api/own")
        fun own() = "own"
    }

    @Requires(property = "spec.name", value = "JavaInterfaceControllerTest")
    @ServerFilter("/java-api/**")
    class AttributeFilter {

        @RequestFilter
        fun addAttribute(request: HttpRequest<*>) {
            request.setAttribute("a-request-attribute", "from filter")
        }
    }
}

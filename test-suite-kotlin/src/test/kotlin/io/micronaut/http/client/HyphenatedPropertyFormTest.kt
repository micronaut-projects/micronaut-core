package io.micronaut.http.client

import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Requires
import io.micronaut.core.annotation.Introspected
import io.micronaut.http.HttpRequest
import io.micronaut.http.MediaType
import io.micronaut.http.annotation.Body
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Post
import io.micronaut.runtime.server.EmbeddedServer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * See https://github.com/micronaut-projects/micronaut-core/issues/5787
 */
class HyphenatedPropertyFormTest {

    @Test
    fun formContainsPropertiesWhoseNamesAreNotJavaIdentifiers() {
        ApplicationContext.run(EmbeddedServer::class.java, mapOf("spec.name" to "HyphenatedPropertyFormTest")).use { server ->
            server.applicationContext.createBean(HttpClient::class.java, server.url).use { client ->
                val request = HttpRequest.POST("/hyphenated-property-form", HyphenatedForm("a", "b"))
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED_TYPE)
                    .accept(MediaType.TEXT_PLAIN_TYPE)

                val form = client.toBlocking().retrieve(request)

                assertEquals(setOf("normalProperty=a", "hyphen-property=b"), form.split("&").toSet())
            }
        }
    }
}

@Introspected
data class HyphenatedForm(val normalProperty: String, val `hyphen-property`: String)

@Requires(property = "spec.name", value = "HyphenatedPropertyFormTest")
@Controller("/hyphenated-property-form")
class HyphenatedPropertyFormController {

    @Post(consumes = [MediaType.APPLICATION_FORM_URLENCODED], produces = [MediaType.TEXT_PLAIN])
    fun echo(@Body form: String) = form
}

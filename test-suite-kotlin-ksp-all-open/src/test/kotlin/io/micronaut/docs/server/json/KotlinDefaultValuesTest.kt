package io.micronaut.docs.server.json

import io.micronaut.core.annotation.Introspected
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import tools.jackson.databind.DatabindException
import tools.jackson.databind.ObjectMapper

/**
 * Default values of Kotlin constructor parameters with Jackson Databind and `jackson-module-kotlin`.
 * See https://github.com/micronaut-projects/micronaut-core/issues/5398 and
 * https://github.com/micronaut-projects/micronaut-core/issues/6534
 */
@MicronautTest
class KotlinDefaultValuesTest(private val objectMapper: ObjectMapper) {

    @Test
    fun `missing properties take the declared defaults when every parameter has one`() {
        assertEquals(ServerSettings(), read<ServerSettings>("{}"))
        assertEquals(ServerSettings(port = 9090), read<ServerSettings>("""{"port":9090}"""))
    }

    @Test
    fun `missing properties take the declared defaults when some parameters have one`() {
        assertEquals(Account("a", true, "user"), read<Account>("""{"id":"a"}"""))
        assertEquals(Account("a", false, "user"), read<Account>("""{"id":"a","enabled":false}"""))
    }

    @Test
    fun `an explicit null is not replaced by the default`() {
        assertEquals(ServerSettings(contextPath = null), read<ServerSettings>("""{"contextPath":null}"""))
        assertThrows(DatabindException::class.java) { read<ServerSettings>("""{"host":null}""") }
    }

    @Test
    fun `a missing property without a default is an error`() {
        assertThrows(DatabindException::class.java) { read<Account>("{}") }
    }

    private inline fun <reified T> read(json: String): T = objectMapper.readValue(json, T::class.java)
}

@Introspected
data class Account(val id: String, val enabled: Boolean = true, val role: String? = "user")

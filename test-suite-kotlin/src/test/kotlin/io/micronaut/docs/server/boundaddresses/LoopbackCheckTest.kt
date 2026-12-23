package io.micronaut.docs.server.boundaddresses

import io.micronaut.context.ApplicationContext
import io.micronaut.runtime.server.EmbeddedServer
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class LoopbackCheckTest {

    @Test
    fun serverBoundToLoopback() {
        contextWithHost("127.0.0.1").use { context ->
            val server = context.getBean(EmbeddedServer::class.java).start()

            assertTrue(context.getBean(LoopbackCheck::class.java).isLoopbackOnly(server))
        }
    }

    @Test
    fun serverBoundToWildcardAddress() {
        contextWithHost("0.0.0.0").use { context ->
            val server = context.getBean(EmbeddedServer::class.java).start()

            assertFalse(server.boundAddresses.isEmpty())
            assertFalse(context.getBean(LoopbackCheck::class.java).isLoopbackOnly(server))
        }
    }

    @Test
    fun serverWithUnknownAddresses() {
        contextWithHost("127.0.0.1").use { context ->
            val server = context.getBean(EmbeddedServer::class.java) // not started

            assertTrue(server.boundAddresses.isEmpty())
            assertFalse(context.getBean(LoopbackCheck::class.java).isLoopbackOnly(server))
        }
    }

    private fun contextWithHost(host: String): ApplicationContext =
        ApplicationContext.run(
            mapOf(
                "micronaut.server.host" to host,
                "micronaut.server.port" to -1
            )
        )
}

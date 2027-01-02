package io.micronaut.docs.server.json

import io.micronaut.core.annotation.Introspected

// tag::class[]
@Introspected
data class ServerSettings(
    val host: String = "localhost",
    val port: Int = 8080,
    val secure: Boolean = true,
    val contextPath: String? = "/"
)
// end::class[]

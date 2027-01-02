/*
 * Copyright 2017-2026 original authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.micronaut.http.server.suspend

import io.micronaut.context.annotation.Property
import io.micronaut.context.annotation.Requires
import io.micronaut.core.annotation.Introspected
import io.micronaut.core.convert.ConversionContext
import io.micronaut.core.convert.TypeConverter
import io.micronaut.core.type.Argument
import io.micronaut.core.type.TypeInformationProvider
import io.micronaut.http.HttpStatus
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Get
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.annotation.Client
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import jakarta.inject.Inject
import jakarta.inject.Singleton
import kotlinx.coroutines.delay
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.Optional

/**
 * The status of a route which returns an empty wrapper must not depend on whether the function
 * suspended before it returned.
 */
@MicronautTest
@Property(name = "spec.name", value = "SuspendEmptyWrapperTest")
class SuspendEmptyWrapperTest {

    @Inject
    @field:Client("/suspend-empty-wrapper")
    lateinit var client: HttpClient

    @Test
    fun `the wrapper is known as one`() {
        assertTrue(Argument.of(Maybe::class.java).isWrapperType)
        assertEquals(HttpStatus.NOT_FOUND, status("/not-suspended-function"))
    }

    @Test
    fun `an empty wrapper has the same status whether or not the function suspends`() {
        assertEquals(HttpStatus.OK, status("/immediate"))
        assertEquals(HttpStatus.OK, status("/delayed"))
    }

    private fun status(uri: String): HttpStatus = try {
        client.toBlocking().exchange<Any>(uri).status()
    } catch (e: HttpClientResponseException) {
        e.status
    }

    @Requires(property = "spec.name", value = "SuspendEmptyWrapperTest")
    @Controller("/suspend-empty-wrapper")
    class MaybeController {

        @Get("/not-suspended-function")
        fun notSuspended(): Maybe<String> = Maybe(null)

        @Get("/immediate")
        suspend fun immediate(): Maybe<String> = Maybe(null)

        @Get("/delayed")
        suspend fun delayed(): Maybe<String> {
            delay(10)
            return Maybe(null)
        }
    }

    @Singleton
    @Requires(property = "spec.name", value = "SuspendEmptyWrapperTest")
    class MaybeToOptionalConverter : TypeConverter<Maybe<*>, Optional<*>> {
        override fun convert(
            value: Maybe<*>,
            targetType: Class<Optional<*>>,
            context: ConversionContext
        ): Optional<Optional<*>> = Optional.of(Optional.ofNullable(value.value))
    }
}

@Introspected
data class Maybe<T>(val value: T?)

class MaybeTypeInformationProvider : TypeInformationProvider {
    override fun isWrapperType(type: Class<*>): Boolean = type == Maybe::class.java
}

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
package io.micronaut.http.server

import io.micronaut.context.annotation.Property
import io.micronaut.context.annotation.Requires
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpStatus
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Get
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.annotation.Client
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import jakarta.inject.Inject
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.toList
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * A suspend route that returns a [Flow] answers with every item of the flow, like a route that is not a suspend
 * function. See https://github.com/micronaut-projects/micronaut-core/issues/10796.
 */
@MicronautTest
@Property(name = "spec.name", value = "SuspendFlowResultTest")
class SuspendFlowResultTest {

    @Inject
    @field:Client("/")
    lateinit var client: HttpClient

    private fun get(path: String): String? {
        val response = client.toBlocking().exchange(HttpRequest.GET<Any>("/suspend-flow$path"), String::class.java)
        assertEquals(HttpStatus.OK, response.status)
        return response.body()
    }

    @Test
    fun `a collected list of a flow is a JSON array`() {
        assertEquals("""[{"content":"hello"},{"content":"world"}]""", get("/list"))
    }

    @Test
    fun `a flow of a route that is not a suspend function is a JSON array`() {
        assertEquals("""[{"content":"hello"},{"content":"world"}]""", get("/blocking"))
    }

    @Test
    fun `a flow of a suspend route is a JSON array of all its items`() {
        assertEquals("""[{"content":"hello"},{"content":"world"}]""", get("/suspend"))
    }

    @Test
    fun `a flow of a suspend route that suspended first is a JSON array of all its items`() {
        assertEquals("""[{"content":"hello"},{"content":"world"}]""", get("/suspended"))
    }

    @Test
    fun `a flow of strings of a suspend route is written like the one of a route that is not a suspend function`() {
        assertEquals(get("/blocking-plain"), get("/suspend-plain"))
        assertEquals(get("/blocking-plain"), get("/suspended-plain"))
    }

    @Test
    fun `an empty flow of a suspend route is an empty JSON array`() {
        assertEquals(get("/blocking-empty"), get("/suspend-empty"))
    }

    data class Value(val content: String)

    @Requires(property = "spec.name", value = "SuspendFlowResultTest")
    @Controller("/suspend-flow")
    class SuspendFlowController {

        @Get("/list")
        suspend fun list(): List<Value> = values().toList()

        @Get("/blocking")
        fun blocking(): Flow<Value> = values()

        @Get("/suspend")
        suspend fun suspend(): Flow<Value> = values()

        @Get("/suspended")
        suspend fun suspended(): Flow<Value> {
            delay(100)
            return values()
        }

        @Get("/blocking-plain")
        fun blockingPlain(): Flow<String> = values().map { it.content }

        @Get("/suspend-plain")
        suspend fun suspendPlain(): Flow<String> = values().map { it.content }

        @Get("/suspended-plain")
        suspend fun suspendedPlain(): Flow<String> {
            delay(100)
            return values().map { it.content }
        }

        @Get("/blocking-empty")
        fun blockingEmpty(): Flow<Value> = emptyFlow()

        @Get("/suspend-empty")
        suspend fun suspendEmpty(): Flow<Value> = emptyFlow()

        private fun values(): Flow<Value> = flow {
            emit(Value("hello"))
            emit(Value("world"))
        }
    }
}

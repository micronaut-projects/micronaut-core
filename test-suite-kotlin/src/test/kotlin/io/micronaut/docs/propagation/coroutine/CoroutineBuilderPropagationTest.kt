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
package io.micronaut.docs.propagation.coroutine

import io.micronaut.context.annotation.Property
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.annotation.Client
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import jakarta.inject.Inject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout

/**
 * The request is available in coroutines that a regular function starts with `runBlocking` or `mono`, and in their
 * children on other dispatchers, when the builder is given the propagated context. See issues 5555 and 10239.
 */
@Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
abstract class CoroutineBuilderPropagationTest {

    @Inject
    @field:Client("/coroutine-builders")
    lateinit var client: HttpClient

    @Test
    fun `the request is available in async blocks nested in runBlocking`() {
        assertEquals("/coroutine-builders/run-blocking|/coroutine-builders/run-blocking", retrieve("/run-blocking"))
    }

    @Test
    fun `the request is available in a mono block`() {
        assertEquals("/coroutine-builders/mono", retrieve("/mono"))
    }

    @Test
    fun `the request is available in a mono block started inside a reactive chain`() {
        assertEquals("path: /coroutine-builders/mono-in-chain", retrieve("/mono-in-chain"))
    }

    private fun retrieve(path: String): String = client.toBlocking().retrieve(path)
}

@MicronautTest
@Property(name = "spec.name", value = "CoroutineBuilderPropagationTest")
@Property(name = "micronaut.propagation", value = "thread-local")
class ThreadLocalCoroutineBuilderPropagationTest : CoroutineBuilderPropagationTest()

@MicronautTest
@Property(name = "spec.name", value = "CoroutineBuilderPropagationTest")
@Property(name = "micronaut.propagation", value = "scoped-value")
class ScopedValueCoroutineBuilderPropagationTest : CoroutineBuilderPropagationTest()

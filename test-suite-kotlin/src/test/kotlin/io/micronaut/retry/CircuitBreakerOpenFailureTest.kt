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
package io.micronaut.retry

import io.micronaut.context.ApplicationContext
import io.micronaut.retry.annotation.CircuitBreaker
import io.micronaut.retry.exception.CircuitOpenException
import jakarta.inject.Singleton
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

/**
 * `throwWrappedException` has three behaviours: a value that equals the default is not the same as none.
 */
class CircuitBreakerOpenFailureTest {

    @Test
    fun testFailureOfTheOpenCircuit() {
        ApplicationContext.run().use { context ->
            val service = context.getBean(OpenFailureService::class.java)
            listOf(service::byDefault, service::wrapped, service::original).forEach { call ->
                assertThrows(IllegalStateException::class.java) { call() }
            }

            assertNull(assertThrows(CircuitOpenException::class.java) { service.byDefault() }.cause)
            assertInstanceOf(IllegalStateException::class.java, assertThrows(CircuitOpenException::class.java) { service.wrapped() }.cause)
            assertThrows(IllegalStateException::class.java) { service.original() }
        }
    }
}

@Singleton
open class OpenFailureService {

    @CircuitBreaker(attempts = "1", delay = "1ms")
    open fun byDefault(): String = throw IllegalStateException("down")

    @CircuitBreaker(attempts = "1", delay = "1ms", throwWrappedException = true)
    open fun wrapped(): String = throw IllegalStateException("down")

    @CircuitBreaker(attempts = "1", delay = "1ms", throwWrappedException = false)
    open fun original(): String = throw IllegalStateException("down")
}

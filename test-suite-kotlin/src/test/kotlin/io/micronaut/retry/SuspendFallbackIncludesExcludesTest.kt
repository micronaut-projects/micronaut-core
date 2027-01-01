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
import io.micronaut.context.annotation.Requires
import io.micronaut.retry.annotation.Fallback
import io.micronaut.retry.annotation.Recoverable
import jakarta.inject.Singleton
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class SuspendFallbackIncludesExcludesTest {

    @Test
    fun fallbackIncludesAndExcludesApplyToSuspendFunctions() {
        ApplicationContext.run(mapOf("spec.name" to "SuspendFallbackIncludesExcludesTest")).use { context ->
            val service: SuspendApi = context.getBean(SuspendService::class.java)

            assertEquals("fallback", runBlocking { service.included(IllegalArgumentException()) })
            assertEquals("fallback", runBlocking { service.excluded(IllegalArgumentException()) })
            assertThrows(IllegalStateException::class.java) {
                runBlocking { service.included(IllegalStateException()) }
            }
            assertThrows(IllegalStateException::class.java) {
                runBlocking { service.excluded(IllegalStateException()) }
            }
        }
    }

    interface SuspendApi {
        suspend fun included(exception: RuntimeException): String

        suspend fun excluded(exception: RuntimeException): String
    }

    @Requires(property = "spec.name", value = "SuspendFallbackIncludesExcludesTest")
    @Singleton
    @Recoverable(api = SuspendApi::class)
    open class SuspendService : SuspendApi {
        override suspend fun included(exception: RuntimeException): String {
            delay(1)
            throw exception
        }

        override suspend fun excluded(exception: RuntimeException): String {
            delay(1)
            throw exception
        }
    }

    @Requires(property = "spec.name", value = "SuspendFallbackIncludesExcludesTest")
    @Singleton
    @Fallback
    open class SuspendFallback : SuspendApi {
        @Fallback(includes = [IllegalArgumentException::class])
        override suspend fun included(exception: RuntimeException): String = "fallback"

        @Fallback(excludes = [IllegalStateException::class])
        override suspend fun excluded(exception: RuntimeException): String = "fallback"
    }
}

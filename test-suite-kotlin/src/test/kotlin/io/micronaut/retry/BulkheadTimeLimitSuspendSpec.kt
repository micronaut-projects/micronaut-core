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
import io.micronaut.retry.annotation.Bulkhead
import io.micronaut.retry.annotation.TimeLimit
import io.micronaut.retry.exception.BulkheadFullException
import io.micronaut.retry.exception.TimeLimitExceededException
import jakarta.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.future.await
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

@Timeout(30)
class BulkheadTimeLimitSuspendSpec {

    @Test
    fun testAFunctionThatRanOutOfTimeWhileItWaitedIsNotCalled() {
        ApplicationContext.run().use { context ->
            val service = context.getBean(SuspendedService::class.java)
            val registry = context.getBean(BulkheadRegistry::class.java)

            runBlocking {
                // a call holds the one place
                val first = async(Dispatchers.Default) { service.holds("first") }
                while (service.called.isEmpty()) {
                    delay(5)
                }

                assertFailsWith<TimeLimitExceededException> { service.limited("second") }
                assertEquals(0, registry.findSnapshot("suspended").orElseThrow().waiting())

                // the place is free, and the call that nobody waits for does not take it
                service.work.complete("done")
                assertEquals("done", first.await())
                delay(100)
                assertEquals(listOf("first"), service.called)
                assertEquals(0, registry.findSnapshot("suspended").orElseThrow().active())
            }
        }
    }

    @Test
    fun testAFunctionThatRanOutOfTimeWhileItRanHoldsItsPlaceUntilItEnds() {
        ApplicationContext.run().use { context ->
            val service = context.getBean(SuspendedService::class.java)
            val registry = context.getBean(BulkheadRegistry::class.java)

            runBlocking {
                assertFailsWith<TimeLimitExceededException> { service.runs("first") }

                // nothing told the function, which goes on
                assertEquals(1, registry.findSnapshot("running").orElseThrow().active())
                assertFailsWith<BulkheadFullException> { service.runs("second") }

                service.work.complete("done")
                while (registry.findSnapshot("running").orElseThrow().active() > 0) {
                    delay(5)
                }
                assertEquals("done", service.runs("third"))
                assertEquals(listOf("first", "third"), service.called)
            }
        }
    }

    @Singleton
    open class SuspendedService {
        val work = CompletableFuture<String>()
        val called = CopyOnWriteArrayList<String>()

        @Bulkhead(name = "suspended", maxConcurrent = "1", maxWait = "10s")
        open suspend fun holds(call: String): String {
            called.add(call)
            return work.await()
        }

        @TimeLimit("150ms")
        @Bulkhead(name = "suspended", maxConcurrent = "1", maxWait = "10s")
        open suspend fun limited(call: String): String {
            called.add(call)
            return "limited"
        }

        @TimeLimit("150ms")
        @Bulkhead(name = "running", maxConcurrent = "1")
        open suspend fun runs(call: String): String {
            called.add(call)
            return work.await()
        }
    }
}

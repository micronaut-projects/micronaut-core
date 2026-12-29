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

import io.micronaut.context.annotation.Requires
// tag::imports[]
import io.micronaut.core.async.propagation.KotlinCoroutinePropagation
import io.micronaut.core.async.propagation.ReactorPropagation
import io.micronaut.core.propagation.PropagatedContext
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Get
import io.micronaut.http.context.ServerRequestContext
import io.micronaut.scheduling.TaskExecutors
import io.micronaut.scheduling.annotation.ExecuteOn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.reactor.mono
import kotlinx.coroutines.runBlocking
import reactor.core.publisher.Mono
import kotlin.concurrent.thread
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
// end::imports[]

@Requires(property = "spec.name", value = "CoroutineBuilderPropagationTest")
// tag::class[]
@Controller("/coroutine-builders")
class CoroutineBuilderController {

    @Get("/run-blocking")
    @ExecuteOn(TaskExecutors.BLOCKING)
    fun blocking(): String = runBlocking(currentContext()) { // <1>
        val first = async(Dispatchers.IO) { requestPath() } // <2>
        val second = async(Dispatchers.IO) { requestPath() }
        first.await() + "|" + second.await()
    }

    @Get("/mono")
    fun reactive(): Mono<String> = mono(currentContext()) { requestPath() }

    @Get("/mono-in-chain")
    fun reactiveChain(): Mono<String> = loadPrefix().flatMap { prefix ->
        Mono.deferContextual { view ->
            val propagated = ReactorPropagation.findPropagatedContext(view) // <3>
                .orElseGet(PropagatedContext::getOrEmpty)
            mono(KotlinCoroutinePropagation.addPropagatedContext(EmptyCoroutineContext, propagated)) {
                prefix + requestPath()
            }
        }
    }

    // Emits on a thread that has no propagated context, as a third-party client can
    private fun loadPrefix(): Mono<String> = Mono.create { sink -> thread { sink.success("path: ") } }

    private fun currentContext(): CoroutineContext =
        KotlinCoroutinePropagation.addPropagatedContext(EmptyCoroutineContext, PropagatedContext.getOrEmpty())

    private suspend fun requestPath(): String {
        delay(10)
        return ServerRequestContext.currentRequest<Any>().map { it.path }.orElse("no request")
    }
}
// end::class[]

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
package io.micronaut.docs.server.functional

// tag::imports[]
import io.micronaut.context.annotation.Requires
import io.micronaut.http.HttpResponse
import io.micronaut.http.HttpStatus
import io.micronaut.scheduling.TaskExecutors
import io.micronaut.web.router.builder.HttpRouteBuilder
import io.micronaut.web.router.builder.HttpRoutes
import jakarta.inject.Singleton
import reactor.core.publisher.Flux

import java.util.Locale
// end::imports[]

@Requires(property = "spec.name", value = "WebSocketRoutesTest")
@Singleton
class WebSocketRoutes extends HttpRoutes:

  override def routes(routes: HttpRouteBuilder): Unit =
    // tag::echo[]
    routes.GET("/echo/{name}").webSocket(ws => ws // <1>
      .onOpen((session, request) => // <2>
        session.sendAsync(s"Hello ${session.getUriVariables.get("name", classOf[String]).orElseThrow()}"))
      .onMessage(classOf[String], (session, message) => session.sendAsync(s"echo $message")) // <3>
      .onError((session, error) => session.sendAsync(s"error ${error.getMessage}")) // <4>
      .onClose((session, reason) => null)) // <5>
    // end::echo[]

    // tag::filter[]
    routes.GET("/private")
      .beforeReplacing(request =>
        if request.getHeaders.findFirst("X-Token").isPresent then null // <1>
        else HttpResponse.status(HttpStatus.FORBIDDEN))
      .and()
      .webSocket(ws => ws
        .onOpen((session, request) => session.sendAsync("welcome")))
    // end::filter[]

    // tag::streams[]
    routes.GET("/ticks").webSocket(ws => ws
      .onOpen((session, request) => session.sendAllAsync(Flux.range(1, 3).map(i => s"tick $i")))) // <1>
    routes.GET("/upper").webSocket(ws => ws
      .onMessageStream(classOf[String], (session, messages) => // <2>
        session.sendAllAsync(Flux.from(messages).map(message => message.toUpperCase(Locale.ROOT))))) // <3>
    // end::streams[]

    // tag::delivery[]
    routes.GET("/jobs")
      .executeOn(TaskExecutors.BLOCKING) // <1>
      .webSocket(ws => ws
        .maxConcurrentMessages(4) // <2>
        .maxPendingMessages(32) // <3>
        .onMessage(classOf[String], (session, job) => session.sendAsync(s"done $job")))
    // end::delivery[]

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

import io.micronaut.context.annotation.Requires
// tag::imports[]
import io.micronaut.http.HttpResponse
import io.micronaut.http.HttpStatus
import io.micronaut.http.MediaType
import io.micronaut.http.body.BodyElements
import io.micronaut.http.exceptions.HttpStatusException
import io.micronaut.http.sse.Event
import io.micronaut.scheduling.TaskExecutors
import io.micronaut.scheduling.TaskScheduler
import io.micronaut.web.router.builder.HttpRouteBuilder
import io.micronaut.web.router.builder.HttpRoutes
import jakarta.inject.Named
import jakarta.inject.Singleton

import java.time.Duration
import java.util.Map as JMap
import java.util.concurrent.CompletableFuture
import java.util.concurrent.atomic.AtomicInteger
import scala.jdk.OptionConverters.*
// end::imports[]

@Requires(property = "spec.name", value = "StreamRoutesTest")
// tag::clazz[]
@Singleton
class StreamRoutes(@Named(TaskExecutors.SCHEDULED) scheduler: TaskScheduler) extends HttpRoutes:

  override def routes(routes: HttpRouteBuilder): Unit =
    routes.GET("/countdown/{from}").executeOn(TaskExecutors.BLOCKING).sse((request, pathVariables, events) => // <1>
      for i <- pathVariables.getInt("from") to 1 by -1 do
        events.send(Event.of(i).id(i.toString)).toCompletableFuture.join()) // <2>
    routes.GET("/ticks").sse((request, pathVariables, events) =>
      events.keepOpen().heartbeat(Duration.ofSeconds(15)) // <3>
      val count = AtomicInteger()
      val sendTick: Runnable = () =>
        val tick = count.incrementAndGet()
        if tick > 3 then
          events.complete() // <4>
        else if events.isWritable then // <5>
          events.send(s"tick $tick")
      val ticks = scheduler.scheduleAtFixedRate(Duration.ZERO, Duration.ofMillis(10), sendTick)
      events.onClose(_ => ticks.cancel(false))) // <6>
    routes.POST("/words").consumes(MediaType.TEXT_PLAIN_TYPE).body(classOf[String]).sse((request, pathVariables, text, events) => // <7>
      text.split(" ").foreach(events.send(_)))
    routes.POST("/messages").consumes(MediaType.TEXT_PLAIN_TYPE)
      .produces(MediaType.TEXT_EVENT_STREAM_TYPE, MediaType.APPLICATION_JSON_TYPE) // <11>
      .body(classOf[String]).sse((request, pathVariables, message, events) =>
        events.header("Session-Id", "s-1") // <9>
        message match
          case "notify" => events.respond(HttpResponse.accepted()) // <10>
          case "ping" => events.respond(HttpResponse.ok(JMap.of("result", "pong")))
          case _ => events.send(s"received $message"))
    routes.GET("/orders/{id}/updates").sse((request, pathVariables, events) =>
      val id = pathVariables.getInt("id")
      if id != 1 then
        throw HttpStatusException(HttpStatus.NOT_FOUND, s"No order $id") // <12>
      events.send(s"order $id shipped"))
    routes.GET("/jobs/{id}").sse((request, pathVariables, events) =>
      events.send("started")
      if pathVariables.getInt("id") == 1 then
        events.send("done")
      else
        events.send(Event.of("the job failed").name("error"))) // <13>
    routes.GET("/feed").sse((request, pathVariables, events) =>
      val last = events.lastEventId().toScala.fold(0)(_.toInt) // <14>
      for i <- last + 1 to 3 do
        val event = Event.of(s"item $i").id(i.toString)
        if i == last + 1 then
          event.retry(Duration.ofSeconds(5)) // <15>
        events.send(event))
    routes.GET("/numbers", (request, pathVariables) =>
      val numbers = Iterator(1, 2, 3)
      HttpResponse.ok(BodyElements.of(() => // <8>
        CompletableFuture.completedFuture(numbers.nextOption().toJava))))
// end::clazz[]

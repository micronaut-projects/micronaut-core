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
import io.micronaut.web.router.builder.HttpRouteBuilder
import io.micronaut.web.router.builder.HttpRoutes
import jakarta.inject.Singleton

import java.net.URI
import java.util.concurrent.atomic.AtomicInteger
// end::imports[]

@Requires(property = "spec.name", value = "RespondRoutesTest")
// tag::clazz[]
@Singleton
class RespondRoutes extends HttpRoutes:

  private val visits = AtomicInteger()

  override def routes(routes: HttpRouteBuilder): Unit =
    routes.GET("/ping") // <1>
      .after((request, response) => response.header("Cache-Control", "max-age=60")).and() // <2>
      .respond(HttpResponse.ok("pong").contentType(MediaType.TEXT_PLAIN_TYPE))
    routes.GET("/old-ping").respond(HttpResponse.permanentRedirect[Any](URI.create("/ping"))) // <3>
    routes.GET("/visits").respond(() =>
      HttpResponse.ok(s"visit ${visits.incrementAndGet()}").contentType(MediaType.TEXT_PLAIN_TYPE)) // <4>
    routes.GET("/greetings/{name}").respond(pathVariables =>
      HttpResponse.ok(s"Hello ${pathVariables.getString("name")}").contentType(MediaType.TEXT_PLAIN_TYPE)) // <5>
    routes.POST("/legacy/webhook").respond(HttpResponse.status[Any](HttpStatus.GONE)) // <6>
// end::clazz[]

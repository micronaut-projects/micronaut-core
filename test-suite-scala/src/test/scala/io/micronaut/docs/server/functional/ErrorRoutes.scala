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
import io.micronaut.http.MediaType
import io.micronaut.web.router.builder.HttpRouteBuilder
import io.micronaut.web.router.builder.HttpRoutes
import jakarta.inject.Singleton

import java.util.Map as JMap
import java.util.concurrent.CompletableFuture
// end::imports[]

// tag::clazz[]
/** Thrown when an order is not known. */
class NoSuchOrder(id: Long) extends RuntimeException(s"No order $id")

// end::clazz[]
@Requires(property = "spec.name", value = "ErrorRoutesTest")
// tag::clazz[]
@Singleton
class ErrorRoutes extends HttpRoutes:

  override def routes(routes: HttpRouteBuilder): Unit =
    routes.error(classOf[NoSuchOrder], (request, error) => // <1>
      HttpResponse.notFound(JMap.of("error", error.getMessage)))
    routes.status(HttpStatus.NOT_FOUND, request => // <2>
      HttpResponse.notFound(JMap.of("error", s"Nothing at ${request.getPath}")))

    routes.GET("/orders/{id}", (request, pathVariables) =>
      throw NoSuchOrder(pathVariables.getLong("id")))

    routes.path("/checkout", checkout =>
      checkout.error(classOf[IllegalArgumentException], (request, error) => // <3>
        HttpResponse.badRequest(JMap.of("invalid", error.getMessage)))
      checkout.errorAsync(classOf[IllegalStateException], (request, error) => // <4>
        CompletableFuture.supplyAsync(() =>
          HttpResponse.status(HttpStatus.CONFLICT).body(JMap.of("conflict", error.getMessage))))
      checkout.POST("/{quantity}", (request, pathVariables) =>
        pathVariables.getInt("quantity") match
          case quantity if quantity <= 0 => throw IllegalArgumentException("quantity must be positive")
          case quantity if quantity > 10 => throw IllegalStateException("not enough stock")
          case quantity => HttpResponse.ok(s"ordered $quantity").contentType(MediaType.TEXT_PLAIN_TYPE))
    )

    routes.GET("/pricing/{quantity}", (request, pathVariables) => // <5>
      if pathVariables.getInt("quantity") <= 0 then
        throw IllegalArgumentException("quantity must be positive")
      HttpResponse.ok("price").contentType(MediaType.TEXT_PLAIN_TYPE))
// end::clazz[]

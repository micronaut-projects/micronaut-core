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
import io.micronaut.context.annotation.Value
import io.micronaut.core.`type`.Argument
import io.micronaut.http.HttpResponse
import io.micronaut.http.HttpStatus
import io.micronaut.http.MediaType
import io.micronaut.web.router.RouteAttributes
import io.micronaut.web.router.builder.HttpRouteBuilder
import io.micronaut.web.router.builder.HttpRoutes
import io.micronaut.web.router.builder.RequestCondition
import io.micronaut.web.router.builder.ValueMatcher
import jakarta.inject.Singleton

import java.time.Instant
import java.util.Set as JSet
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
// end::imports[]

@Requires(property = "spec.name", value = "ConditionRoutesTest")
@Singleton
class ConditionRoutes(@Value("${management.port}") managementPort: Int) extends HttpRoutes:

  private val Shops = JSet.of("north", "south")
  private val Order = Argument.mapOf(classOf[String], classOf[Object])

  override def routes(routes: HttpRouteBuilder): Unit =
    // tag::where[]
    routes.GET("/search")
      .where(RequestCondition.any( // <1>
        RequestCondition.header("X-Beta"),
        RequestCondition.query("beta", "true")))
      .order(-1) // <2>
      .handle((request, pathVariables) => text("beta search"))
    routes.GET("/search", (request, pathVariables) => text("search")) // <3>
    // end::where[]

    // tag::constrain[]
    routes.path("/shops/{shop}", shop =>
      shop.constrain("shop", Shops) // <1>
      shop.GET("/stock", (request, pathVariables) => text(s"stock of ${pathVariables.getString("shop")}"))
    )
    routes.GET("/items/{id}")
      .constrain("id", classOf[java.lang.Long], id => id > 0) // <2>
      .order(-1)
      .handle((request, pathVariables) => text(s"item ${pathVariables.getLong("id")}"))
    routes.GET("/items/{name}", (request, pathVariables) => text(s"item named ${pathVariables.getString("name")}")) // <3>
    // end::constrain[]

    // tag::matchers[]
    routes.GET("/downloads/{file}")
      .where(RequestCondition.header("X-Channel", ValueMatcher.oneOf("beta", "canary").ignoringCase()) // <1>
        .or(RequestCondition.cookie("channel", ValueMatcher.equalTo("beta"))))
      .where(RequestCondition.peerAddress("127.0.0.0/8", "::1")) // <2>
      .where(RequestCondition.after(Instant.parse("2026-01-01T00:00:00Z"))) // <3>
      .constrain("file", ValueMatcher.endsWith(".zip")) // <4>
      .handle((request, pathVariables) => text(s"download ${pathVariables.getString("file")}"))
    // end::matchers[]

    // tag::body[]
    routes.POST("/orders")
      .where(RequestCondition.body(Order, order => order.get("kind") == "express")) // <1>
      .order(-1) // <2>
      .body(Order)
      .handle((request, pathVariables, order) => text(s"express order ${order.get("id")}"))
    routes.POST("/orders").body(Order).handle((request, pathVariables, order) => text(s"order ${order.get("id")}")) // <3>
    routes.POST("/imports")
      .where(RequestCondition.bodyText(text => text.startsWith("id,")).maxBytes(1024)) // <4>
      .consumesAll()
      .handle((request, pathVariables) => text("csv import"))
    routes.POST("/payments")
      .where(RequestCondition.bodyAsync(Order, order => isKnownCustomer(order.get("customer")))) // <5>
      .body(Order)
      .handle((request, pathVariables, order) => text(s"payment of ${order.get("customer")}"))
    // end::body[]

    // tag::attributes[]
    routes.path("/reports", reports =>
      reports.attribute("role", "auditor") // <1>
      reports.beforeReplacing(request =>
        val role = RouteAttributes.getRouteInfo(request) // <2>
          .flatMap(route => route.getAttribute("role", classOf[String]))
          .orElseThrow()
        if role == request.getHeaders.get("X-Role") then null else HttpResponse.status(HttpStatus.FORBIDDEN)
      )
      reports.GET("/daily", (request, pathVariables) => text("daily report"))
      reports.GET("/salaries")
        .attribute("role", "admin") // <3>
        .handle((request, pathVariables) => text("salaries"))
    )
    // end::attributes[]

    // tag::port[]
    routes.path("/management", management =>
      management.port(managementPort) // <1>
      management.GET("/health", (request, pathVariables) => text("UP"))
    )
    // end::port[]

  private def isKnownCustomer(customer: Any): CompletionStage[java.lang.Boolean] =
    // e.g. a lookup in a database
    CompletableFuture.supplyAsync(() => customer == "alice")

  private def text(text: String): HttpResponse[?] =
    HttpResponse.ok(text).contentType(MediaType.TEXT_PLAIN_TYPE)

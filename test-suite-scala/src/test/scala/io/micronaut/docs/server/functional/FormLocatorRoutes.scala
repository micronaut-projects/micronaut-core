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
import io.micronaut.core.`type`.Argument
import io.micronaut.http.HttpResponse
import io.micronaut.web.router.builder.HttpRouteBuilder
import io.micronaut.web.router.builder.HttpRoutes
import io.micronaut.web.router.builder.LocatedHttpRouteBuilder
import io.micronaut.web.router.builder.LocatedRoutes
import jakarta.inject.Singleton
// end::imports[]

@Requires(property = "spec.name", value = "FormLocatorRoutesTest")
// tag::clazz[]
@Singleton
class FormLocatorRoutes extends HttpRoutes:

  override def routes(routes: HttpRouteBuilder): Unit =
    routes.locator("/carts") // <1>
      .form() // <2>
      .locate((request, pathVariables, form) =>
        Cart(form.find("customer", classOf[String]).orElse("guest")), CartRoutes) // <3>

/** A located target: the cart of a customer. */
case class Cart(customer: String)

/** The routes of a located cart. */
object CartRoutes extends LocatedRoutes[Cart]:

  override def targetType(): Argument[Cart] = Argument.of(classOf[Cart])

  override def routes(cart: LocatedHttpRouteBuilder[Cart]): Unit =
    cart.POST("/items").form().handle((request, pathVariables, located, form) => // <4>
      HttpResponse.ok(s"${located.customer} added ${form.getString("item")}"))
    cart.GET("/").handle((request, pathVariables, located) => HttpResponse.ok(located.customer)) // <5>
// end::clazz[]

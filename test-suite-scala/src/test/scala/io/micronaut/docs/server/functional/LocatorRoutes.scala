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

import java.util.concurrent.CompletableFuture
// end::imports[]

@Requires(property = "spec.name", value = "LocatorRoutesTest")
// tag::clazz[]
@Singleton
class LocatorRoutes extends HttpRoutes:

  private val shops = Map(
    "north" -> Shop("north", List("tea", "coffee")),
    "south" -> Shop("south", List("juice"))
  )

  private val shopRoutes = ShopRoutes() // <1>

  override def routes(routes: HttpRouteBuilder): Unit =
    routes.locate("/shops/{shop}", (request, pathVariables) => // <2>
      shops.get(pathVariables.getString("shop")).orNull, shopRoutes)

    routes.locateAsync("/remote-shops/{shop}", (request, pathVariables) => // <3>
      CompletableFuture.supplyAsync(() => shops.get(pathVariables.getString("shop")).orNull), shopRoutes)

    routes.locate("/archived-shops/{shop}", (request, pathVariables) => // <4>
      shops.get(pathVariables.getString("shop")).orNull, shop => if shop.items.size > 1 then shopRoutes else SmallShopRoutes)

/** A located target: a shop and its items. */
case class Shop(name: String, items: List[String])

/** The routes of a located shop. */
class ShopRoutes extends LocatedRoutes[Shop]:

  override def targetType(): Argument[Shop] = // <5>
    Argument.of(classOf[Shop])

  override def routes(shop: LocatedHttpRouteBuilder[Shop]): Unit = // <6>
    shop.GET("/").handle((request, pathVariables, located) => HttpResponse.ok(located.name))
    shop.GET("/items/{index}").handle((request, pathVariables, located) =>
      HttpResponse.ok(located.items(pathVariables.getInt("index"))))

/** The routes of a shop with a single item. */
object SmallShopRoutes extends LocatedRoutes[Shop]:

  override def targetType(): Argument[Shop] = Argument.of(classOf[Shop])

  override def routes(shop: LocatedHttpRouteBuilder[Shop]): Unit =
    shop.GET("/item", (request, pathVariables) =>
      HttpResponse.ok(LocatedRoutes.locatedTarget(pathVariables, classOf[Shop]).items.head)) // <7>
// end::clazz[]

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
import io.micronaut.core.annotation.Introspected
import io.micronaut.http.HttpResponse
import io.micronaut.web.router.builder.HttpRouteBuilder
import io.micronaut.web.router.builder.HttpRoutes
import jakarta.inject.Singleton
import jakarta.validation.Valid
import jakarta.validation.constraints.NotBlank

import scala.beans.BeanProperty

@Requires(property = "spec.name", value = "ValidatedRoutesTest")
@Singleton
class ValidatedRoutes(products: ProductService) extends HttpRoutes:

  override def routes(routes: HttpRouteBuilder): Unit =
    // tag::route[]
    routes.POST("/products").body(classOf[Product]).handle((request, pathVariables, product) =>
      HttpResponse.created(products.save(product))) // <1>
    // end::route[]

@Introspected
case class Product(@NotBlank @BeanProperty name: String)

@Requires(property = "spec.name", value = "ValidatedRoutesTest")
// tag::service[]
@Singleton
class ProductService:

  def save(@Valid product: Product): Product = // <1>
    product
// end::service[]

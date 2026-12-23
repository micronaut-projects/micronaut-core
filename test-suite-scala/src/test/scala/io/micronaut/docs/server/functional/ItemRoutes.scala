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
import io.micronaut.context.annotation.Factory
import io.micronaut.context.annotation.Requires
import io.micronaut.http.HttpMethod
import io.micronaut.http.HttpResponse
import io.micronaut.http.MediaType
import io.micronaut.scheduling.TaskExecutors
import io.micronaut.web.router.builder.HttpRouteBuilder
import io.micronaut.web.router.builder.HttpRoutes
import jakarta.inject.Singleton

import java.util.Set as JSet
// end::imports[]

@Requires(property = "spec.name", value = "ItemRoutesTest")
// tag::clazz[]
@Factory
class ItemRoutes:

  @Singleton
  def itemRoutes(items: ItemRepository): HttpRoutes = // <1>
    routes =>
      routes.GET("/items/{id}", (request, pathVariables) => // <2>
        HttpResponse.ok(items.find(pathVariables.getLong("id"))))
      routes.POST("/items") // <3>
        .body(classOf[Item]) // <4>
        .handle((request, pathVariables, item) => HttpResponse.created(items.save(item)))
      routes.GET("/items/{id}/name")
        .produces(MediaType.TEXT_PLAIN_TYPE) // <5>
        .handle((request, pathVariables) => HttpResponse.ok(items.find(pathVariables.getLong("id")).name))
      routes.DELETE("/items/{id}")
        .executeOn(TaskExecutors.BLOCKING) // <6>
        .handle((request, pathVariables) =>
          items.delete(pathVariables.getLong("id"))
          HttpResponse.noContent())
      routes.route(JSet.of(HttpMethod.PUT, HttpMethod.PATCH), "/items/{id}/touch") // <7>
        .produces(MediaType.TEXT_PLAIN_TYPE)
        .handle((request, pathVariables) =>
          HttpResponse.ok(s"touched ${pathVariables.getLong("id")} with ${request.getMethod}"))
      routes.route("PROPFIND", "/items").handle((request, pathVariables) => // <8>
        HttpResponse.ok(s"items: ${request.getMethodName}").contentType(MediaType.TEXT_PLAIN_TYPE))
      routes.GET("/items/count").handleAsync((request, pathVariables) => // <9>
        items.countAsync().thenApply(count => HttpResponse.ok(count)))
      routes.POST("/items/async")
        .body(classOf[Item])
        .handleAsync((request, pathVariables, item) =>
          items.saveAsync(item).thenApply(saved => HttpResponse.created(saved))) // <10>
      routes.POST("/items/optional")
        .body(HttpRouteBuilder.nullableBody(classOf[Item])) // <11>
        .handle((request, pathVariables, item) =>
          Option(item).fold(HttpResponse.noContent())(item => HttpResponse.created(items.save(item))))
// end::clazz[]

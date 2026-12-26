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
import io.micronaut.context.annotation.Value
import io.micronaut.http.HttpResponse
import io.micronaut.http.HttpStatus
import io.micronaut.http.MediaType
import io.micronaut.web.router.builder.HttpRouteBuilder
import io.micronaut.web.router.builder.HttpRoutes
import jakarta.inject.Singleton

import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.CompletableFuture
// end::imports[]

@Requires(property = "spec.name", value = "BodyRoutesTest")
// tag::clazz[]
@Singleton
class BodyRoutes(items: ItemRepository, @Value("${uploads.directory}") uploads: Path) extends HttpRoutes:

  override def routes(routes: HttpRouteBuilder): Unit =
    routes.POST("/async/items").body().handleAsync((request, pathVariables, body) =>
      body.body(classOf[Item]) // <1>
        .thenCompose(items.saveAsync)
        .thenApply(item => HttpResponse.created(item)))

    routes.POST("/async/items/import").body().handleAsync((request, pathVariables, body) =>
      body.elements(classOf[Item]) // <2>
        .forEach(items.saveAsync)
        .thenApply(_ => HttpResponse.accepted()))

    routes.POST("/async/notes")
      .consumes(MediaType.TEXT_PLAIN_TYPE)
      .body().handleAsync((request, pathVariables, body) =>
        body.text(1024) // <3>
          .thenApply(text => HttpResponse.ok(s"received ${text.length} characters")))

    routes.PUT("/async/files").consumes(MediaType.APPLICATION_OCTET_STREAM_TYPE).body().handleAsync((request, pathVariables, body) =>
      val destination = uploads.resolve(s"${UUID.randomUUID()}.bin")
      body.transferTo(destination) // <4>
        .thenApply(_ => HttpResponse.created(destination.getFileName.toString)))

    routes.POST("/async/guarded").consumes(MediaType.APPLICATION_OCTET_STREAM_TYPE).body().handleAsync((request, pathVariables, body) =>
      if request.getHeaders.findFirst("X-Token").isEmpty then
        CompletableFuture.completedFuture(HttpResponse.status(HttpStatus.UNAUTHORIZED)) // <5>
      else
        body.bytes(64 * 1024)
          .thenApply(bytes => HttpResponse.ok(s"accepted ${bytes.length} bytes")))
// end::clazz[]

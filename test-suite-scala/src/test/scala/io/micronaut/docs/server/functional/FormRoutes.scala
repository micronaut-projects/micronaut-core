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
import io.micronaut.http.MediaType
import io.micronaut.web.router.builder.HttpRouteBuilder
import io.micronaut.web.router.builder.HttpRoutes
import jakarta.inject.Singleton

import java.nio.file.Path
import java.util.UUID
// end::imports[]

@Requires(property = "spec.name", value = "FormRoutesTest")
// tag::clazz[]
@Singleton
class FormRoutes(@Value("${uploads.directory}") uploads: Path) extends HttpRoutes:

  override def routes(routes: HttpRouteBuilder): Unit =
    routes.POST("/forms/signup").form().handle((request, pathVariables, form) => // <1>
      HttpResponse.ok(s"Welcome ${form.getString("name")}, ${form.getInt("age", 18)}")
        .contentType(MediaType.TEXT_PLAIN_TYPE))

    routes.POST("/forms/profile").consumes(MediaType.MULTIPART_FORM_DATA_TYPE).body().handleAsync((request, pathVariables, body) =>
      body.form().thenCompose(form => // <2>
        val avatar = form.getFile("avatar") // <3>
        avatar.bytes(1024 * 1024)
          .thenApply(bytes =>
            HttpResponse.ok(s"${form.getString("name")} sent ${avatar.fileName()}, ${bytes.length} bytes")
              .contentType(MediaType.TEXT_PLAIN_TYPE))
      ))

    routes.POST("/forms/upload").consumes(MediaType.MULTIPART_FORM_DATA_TYPE).body().handleAsync((request, pathVariables, body) =>
      val destination = uploads.resolve(s"${UUID.randomUUID()}.upload")
      body.parts() // <4>
        .part("file", part => part.file().transferTo(destination)) // <5>
        .thenApply(found =>
          if found then
            HttpResponse.created(destination.getFileName.toString).contentType(MediaType.TEXT_PLAIN_TYPE)
          else
            HttpResponse.badRequest("no file")))
// end::clazz[]

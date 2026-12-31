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
import io.micronaut.http.MediaType
import io.micronaut.http.server.routes.StaticResources
import io.micronaut.scheduling.TaskExecutors
import io.micronaut.web.router.builder.HttpRouteBuilder
import io.micronaut.web.router.builder.HttpRoutes
import jakarta.inject.Singleton
// end::imports[]

@Requires(property = "spec.name", value = "StaticResourceRoutesTest")
// tag::clazz[]
@Singleton
class StaticResourceRoutes(@Value("${site.directory}") siteDirectory: String) extends HttpRoutes:

  override def routes(routes: HttpRouteBuilder): Unit =
    // tag::resources[]
    routes.GET("/assets") // <1>
      .after((request, response) => response.header("X-Assets", "true")).and() // <2>
      .resources(StaticResources.classpath("functional-static/assets") // <3>
        .cacheControl("public, max-age=31536000, immutable")) // <4>

    routes.GET("/site").resources(StaticResources.fileSystem(siteDirectory)) // <5>
    // end::resources[]

    // tag::group[]
    routes.path("/manual", manual =>
      manual.produces(MediaType.APPLICATION_JSON_TYPE) // <1>
      manual.executeOn(TaskExecutors.BLOCKING) // <2>
      manual.after((request, response) => response.header("X-Manual", "true")) // <3>
      manual.GET("").resources(StaticResources.classpath("functional-static/manual")) // <4>
    )
    // end::group[]

    // tag::hidden[]
    routes.GET("/public").resources(StaticResources.fileSystem(siteDirectory).hiddenFiles(true)) // <1>
    // end::hidden[]

    // tag::compressed[]
    routes.GET("/bundle").resources(StaticResources.fileSystem(siteDirectory)
      .preCompressed(true) // <1>
      .cache(256, 64 * 1024)) // <2>
    // end::compressed[]
// end::clazz[]

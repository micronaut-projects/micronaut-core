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
import io.micronaut.core.propagation.PropagatedContext
import io.micronaut.core.propagation.PropagatedContextElement
import io.micronaut.http.HttpResponse
import io.micronaut.http.HttpStatus
import io.micronaut.http.MediaType
import io.micronaut.scheduling.TaskExecutors
import io.micronaut.web.router.builder.HttpRouteBuilder
import io.micronaut.web.router.builder.HttpRoutes
import jakarta.inject.Singleton

import java.net.URI
import java.util.List as JList
// end::imports[]

/** The tenant of a request, propagated to the filters and the handlers. */
case class Tenant(id: String) extends PropagatedContextElement

@Requires(property = "spec.name", value = "GroupRoutesTest")
@Singleton
class GroupRoutes extends HttpRoutes:

  override def routes(routes: HttpRouteBuilder): Unit =
    // tag::groups[]
    routes.path("/api", api => // <1>
      api.beforeReplacing((request, propagatedContext) => // <2>
        Option(request.getHeaders.get("X-Tenant")) match
          case Some(tenant) =>
            propagatedContext.add(Tenant(tenant))
            null
          case None =>
            HttpResponse.badRequest("Missing tenant")
      )
      api.after((request, response) => response.header("X-Api", "v1")) // <3>

      api.GET("/orders", (request, pathVariables) =>
        text(s"orders of ${PropagatedContext.get().get(classOf[Tenant]).id}"))

      api.path("/admin", admin => // <4>
        admin.beforeReplacing(request =>
          if request.getHeaders.get("X-Role") == "admin" then null else HttpResponse.status(HttpStatus.FORBIDDEN))
        admin.GET("/users", (request, pathVariables) => text("users"))
      )

      api.GET("/reports/{id}")
        .before(request => // <5>
          request.getHeaders.add("X-Report-Format", "summary"))
        .and()
        .afterReplacing((request, response) => // <6>
          if response.getStatus == HttpStatus.OK && request.getHeaders.findFirst("X-Legacy").isPresent then
            HttpResponse.status(HttpStatus.GONE)
          else
            null)
        .and()
        .handle((request, pathVariables) =>
          text(s"report ${pathVariables.getInt("id")} as ${request.getHeaders.get("X-Report-Format")}"))

      api.GET("/", (request, pathVariables) => text(s"api of ${PropagatedContext.get().get(classOf[Tenant]).id}")) // <7>
    )
    // end::groups[]

    // tag::groupSettings[]
    routes.path("/notes", notes =>
      notes.consumes(MediaType.TEXT_PLAIN_TYPE).produces(MediaType.TEXT_PLAIN_TYPE) // <1>
      notes.executeOn(TaskExecutors.BLOCKING) // <2>

      notes.POST("/").body(classOf[String]).handle((request, pathVariables, text) => HttpResponse.ok(s"saved $text"))
      notes.POST("/items")
        .consumes(MediaType.APPLICATION_JSON_TYPE) // <3>
        .body(classOf[Item]).handle((request, pathVariables, item) => HttpResponse.ok(s"saved ${item.name}"))
      notes.GET("/count")
        .nonBlocking() // <4>
        .handle((request, pathVariables) => HttpResponse.ok("1"))

      notes.path("/drafts", drafts =>
        drafts.GET("/", (request, pathVariables) => HttpResponse.ok(JList.of(Item(1, "draft"))))
        drafts.produces(MediaType.APPLICATION_JSON_TYPE) // <5>
      )
    )
    // end::groupSettings[]

    // tag::serverFilters[]
    routes.serverFilter("/api/**").order(100) // <1>
      .after((request, response) => response.header("X-Served-By", "api"))

    routes.serverFilter("/v1/**").preMatching() // <2>
      .before(request =>
        request.uri(URI.create(request.getUri.toString.replaceFirst("^/v1", "/api"))))
    // end::serverFilters[]

    // tag::filterExecutor[]
    routes.GET("/audit/{id}")
      .before(request => // <1>
        request.setAttribute("audit-thread", Thread.currentThread().getName))
      .executeOn(TaskExecutors.BLOCKING) // <2>
      .and() // <3>
      .after((request, response) => response.header("X-Audited", "true"))
      .and()
      .handle((request, pathVariables) =>
        text(s"audited on ${request.getAttribute("audit-thread", classOf[String]).orElse("none")}"))
    // end::filterExecutor[]

  private def text(text: String): HttpResponse[?] =
    HttpResponse.ok(text).contentType(MediaType.TEXT_PLAIN_TYPE)

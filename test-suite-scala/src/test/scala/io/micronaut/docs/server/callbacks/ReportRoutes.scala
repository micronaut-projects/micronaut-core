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
package io.micronaut.docs.server.callbacks

import io.micronaut.context.annotation.Requires
// tag::imports[]
import io.micronaut.http.HttpResponse
import io.micronaut.http.MediaType
import io.micronaut.http.ServerHttpRequest
import io.micronaut.web.router.builder.HttpRouteBuilder
import io.micronaut.web.router.builder.HttpRoutes
import jakarta.inject.Singleton
// end::imports[]

@Requires(property = "spec.name", value = "ReportRoutesTest")
// tag::clazz[]
@Singleton
class ReportRoutes(reports: Reports) extends HttpRoutes:

  override def routes(routes: HttpRouteBuilder): Unit =
    routes.GET("/reports/{id}").handleAsync { (request, pathVariables) =>
      val id = pathVariables.getString("id")
      val report = reports.generate(id)
      request match
        case serverRequest: ServerHttpRequest[?] =>
          serverRequest.whenAbandoned(() => report.cancel(true)) // <1>
          serverRequest.whenResponseCompleted(failure => reports.completed(id, failure)) // <2>
        case _ =>
      report.thenApply(text => HttpResponse.ok(text).contentType(MediaType.TEXT_PLAIN_TYPE))
    }
// end::clazz[]

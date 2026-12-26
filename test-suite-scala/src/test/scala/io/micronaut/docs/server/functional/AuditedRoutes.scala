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
import io.micronaut.context.BeanContext
import io.micronaut.context.annotation.Executable
import io.micronaut.context.annotation.Requires
import io.micronaut.core.annotation.AnnotationValue
import io.micronaut.core.version.annotation.Version
import io.micronaut.http.HttpMethod
import io.micronaut.http.HttpResponse
import io.micronaut.http.MediaType
import io.micronaut.http.MutableHttpResponse
import io.micronaut.http.annotation.FilterMatcher
import io.micronaut.http.annotation.ResponseFilter
import io.micronaut.http.annotation.ServerFilter
import io.micronaut.scheduling.TaskExecutors
import io.micronaut.web.router.builder.HttpRouteBuilder
import io.micronaut.web.router.builder.HttpRoutes
import jakarta.inject.Singleton

import java.lang.annotation.Retention
import java.lang.annotation.RetentionPolicy
import scala.annotation.StaticAnnotation
// end::imports[]

// tag::annotations[]
@FilterMatcher // <1>
@Retention(RetentionPolicy.RUNTIME)
class Audited extends StaticAnnotation, java.lang.annotation.Annotation:
  override def annotationType(): Class[? <: java.lang.annotation.Annotation] = classOf[Audited]

@Audited
@ServerFilter(Array("/**"))
@Requires(property = "spec.name", value = "AuditedRoutesTest")
class AuditFilter: // <2>

  @ResponseFilter
  def audit(response: MutableHttpResponse[?]): Unit =
    response.header("X-Audited", "true")

@Singleton
@Requires(property = "spec.name", value = "AuditedRoutesTest")
class Payments:

  @Executable
  @Audited
  def pay(amount: Long): String = // <3>
    s"paid $amount"
// end::annotations[]

@Requires(property = "spec.name", value = "AuditedRoutesTest")
@Singleton
class AuditedRoutes(beanContext: BeanContext, payments: Payments) extends HttpRoutes:

  override def routes(routes: HttpRouteBuilder): Unit =
    // tag::annotationRoutes[]
    routes.path("/admin", admin =>
      admin.executeOn(TaskExecutors.BLOCKING) // <1>
        .annotate(classOf[Audited]) // <2>
        .annotate(classOf[Version], version => version.value("2"))
      admin.GET("/users", (request, pathVariables) =>
        HttpResponse.ok(s"users on ${Thread.currentThread().getName}").contentType(MediaType.TEXT_PLAIN_TYPE))
      admin.DELETE("/users/{id}", (request, pathVariables) =>
        HttpResponse.ok(s"deleted ${pathVariables.getLong("id")}").contentType(MediaType.TEXT_PLAIN_TYPE))
    )
    routes.POST("/payments/{amount}")
      .annotationMetadata(beanContext.getBeanDefinition(classOf[Payments]).getRequiredMethod("pay", classOf[Long])) // <3>
      .handle((request, pathVariables) =>
        HttpResponse.ok(payments.pay(pathVariables.getLong("amount"))).contentType(MediaType.TEXT_PLAIN_TYPE))
    routes.POST("/refunds/{amount}")
      .annotate(classOf[Audited]) // <4>
      .handle((request, pathVariables) =>
        HttpResponse.ok(s"refunded ${pathVariables.getLong("amount")}").contentType(MediaType.TEXT_PLAIN_TYPE))
    routes.GET("/receipts/{id}")
      .annotate(AnnotationValue.builder(classOf[Version]).value("1").build()) // <5>
      .handle((request, pathVariables) =>
        HttpResponse.ok(s"receipt v1 ${pathVariables.getLong("id")}").contentType(MediaType.TEXT_PLAIN_TYPE))
    routes.GET("/receipts/{id}")
      .annotate(classOf[Version], version => version.value("2")) // <6>
      .annotate(classOf[Audited])
      .handle((request, pathVariables) =>
        HttpResponse.ok(s"receipt v2 ${pathVariables.getLong("id")}").contentType(MediaType.TEXT_PLAIN_TYPE))
    routes.GET("/prices", (request, pathVariables) =>
      HttpResponse.ok("prices").contentType(MediaType.TEXT_PLAIN_TYPE))
    // end::annotationRoutes[]

    routes.route(HttpMethod.GET, "/balance/{account}").handle((request, pathVariables) =>
      HttpResponse.ok(s"balance of ${pathVariables.getString("account")}").contentType(MediaType.TEXT_PLAIN_TYPE))

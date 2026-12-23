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

import io.micronaut.context.annotation.Property
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import io.micronaut.http.HttpStatus
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.annotation.Client
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

@MicronautTest
@Property(name = "spec.name", value = "AuditedRoutesTest")
@Property(name = "micronaut.router.versioning.enabled", value = "true")
@Property(name = "micronaut.router.versioning.header.enabled", value = "true")
class AuditedRoutesTest(@Client("/") client: HttpClient):

  private def exchange(request: HttpRequest[?]): HttpResponse[String] =
    client.toBlocking.exchange(request, classOf[String])

  private def audited(response: HttpResponse[?]): String =
    response.getHeaders.get("X-Audited")

  @Test
  def theAnnotationsOfARouteBindAFilter(): Unit =
    val payment = exchange(HttpRequest.POST("/payments/10", ""))
    assertEquals("paid 10", payment.body())
    assertEquals("true", audited(payment))

    val refund = exchange(HttpRequest.POST("/refunds/5", ""))
    assertEquals("refunded 5", refund.body())
    assertEquals("true", audited(refund))

    val prices = exchange(HttpRequest.GET[Any]("/prices"))
    assertEquals("prices", prices.body())
    assertNull(audited(prices))

  @Test
  def theVersionAnnotationOfARouteSelectsIt(): Unit =
    val v1 = exchange(HttpRequest.GET[Any]("/receipts/7").header("X-API-VERSION", "1"))
    assertEquals("receipt v1 7", v1.body())
    assertNull(audited(v1))

    val v2 = exchange(HttpRequest.GET[Any]("/receipts/7").header("X-API-VERSION", "2"))
    assertEquals("receipt v2 7", v2.body())
    assertEquals("true", audited(v2))

  @Test
  def theRoutesOfAGroupHaveItsExecutorAndAnnotations(): Unit =
    val users = exchange(HttpRequest.GET[Any]("/admin/users").header("X-API-VERSION", "2"))
    // the blocking executor, not the event loop
    assertFalse(users.body().contains("EventLoop"), users.body())
    assertEquals("true", audited(users))

    val deleted = exchange(HttpRequest.DELETE[Any]("/admin/users/3").header("X-API-VERSION", "2"))
    assertEquals("deleted 3", deleted.body())
    assertEquals("true", audited(deleted))

    // the routes of the group answer the version 2 only
    val v1 = assertThrows(classOf[HttpClientResponseException], () =>
      exchange(HttpRequest.GET[Any]("/admin/users").header("X-API-VERSION", "1")))
    assertEquals(HttpStatus.NOT_FOUND, v1.getStatus)

  @Test
  def aDeclaredRoute(): Unit =
    assertEquals("balance of main", client.toBlocking.retrieve("/balance/main"))

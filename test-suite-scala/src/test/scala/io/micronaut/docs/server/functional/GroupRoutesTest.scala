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
import io.micronaut.http.MediaType
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.annotation.Client
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

@MicronautTest
@Property(name = "spec.name", value = "GroupRoutesTest")
class GroupRoutesTest(@Client("/") client: HttpClient):

  private def tenantRequest(uri: String) = HttpRequest.GET[Any](uri).header("X-Tenant", "acme")

  private def exchange(request: HttpRequest[?]): HttpResponse[String] =
    client.toBlocking.exchange(request, classOf[String])

  private def fails(request: HttpRequest[?]): HttpClientResponseException =
    assertThrows(classOf[HttpClientResponseException], () => exchange(request))

  private def contentType(response: HttpResponse[?]): String =
    response.getContentType.map(_.getName).orElse(null)

  @Test
  def theGroupFiltersApplyToEveryRouteOfTheGroup(): Unit =
    val orders = exchange(tenantRequest("/api/orders"))
    assertEquals("orders of acme", orders.body())
    assertEquals("v1", orders.getHeaders.get("X-Api"))
    assertEquals("api", orders.getHeaders.get("X-Served-By"))

    val noTenant = fails(HttpRequest.GET[Any]("/api/orders"))
    assertEquals(HttpStatus.BAD_REQUEST, noTenant.getStatus)
    assertEquals("v1", noTenant.getResponse.getHeaders.get("X-Api"))

  @Test
  def aRouteWithoutAPathIsAtThePrefixOfTheGroup(): Unit =
    assertEquals("api of acme", exchange(tenantRequest("/api")).body())

  @Test
  def aNestedGroupAddsItsFilters(): Unit =
    assertEquals(HttpStatus.FORBIDDEN, fails(tenantRequest("/api/admin/users")).getStatus)
    assertEquals("users", exchange(tenantRequest("/api/admin/users").header("X-Role", "admin")).body())

  @Test
  def routeFiltersChangeTheRequestAndReplaceTheResponse(): Unit =
    assertEquals("report 7 as summary", exchange(tenantRequest("/api/reports/7")).body())
    assertEquals(HttpStatus.GONE, fails(tenantRequest("/api/reports/7").header("X-Legacy", "true")).getStatus)

  @Test
  def serverFiltersFilterEveryRequestOfTheirPatterns(): Unit =
    val notFound = fails(tenantRequest("/api/missing"))
    assertEquals(HttpStatus.NOT_FOUND, notFound.getStatus)
    assertEquals("api", notFound.getResponse.getHeaders.get("X-Served-By"))
    assertNull(notFound.getResponse.getHeaders.get("X-Api"))

    assertEquals("orders of acme", exchange(tenantRequest("/v1/orders")).body())

  @Test
  def theRoutesOfAGroupHaveItsMediaTypesAndItsExecutor(): Unit =
    val saved = exchange(HttpRequest.POST("/notes", "hello").contentType(MediaType.TEXT_PLAIN_TYPE))
    assertEquals("saved hello", saved.body())
    assertEquals(MediaType.TEXT_PLAIN, contentType(saved))
    val unsupported = fails(HttpRequest.POST("/notes", "{}").contentType(MediaType.APPLICATION_JSON_TYPE))
    assertEquals(HttpStatus.UNSUPPORTED_MEDIA_TYPE, unsupported.getStatus)

    val item = HttpRequest.POST("/notes/items", Item(1, "pen")).contentType(MediaType.APPLICATION_JSON_TYPE)
    assertEquals("saved pen", exchange(item).body())
    assertEquals("1", exchange(HttpRequest.GET[Any]("/notes/count")).body())

    val drafts = exchange(HttpRequest.GET[Any]("/notes/drafts"))
    assertEquals(MediaType.APPLICATION_JSON, contentType(drafts))
    assertEquals("""[{"id":1,"name":"draft"}]""", drafts.body())
    val notAcceptable = fails(HttpRequest.GET[Any]("/notes/drafts").accept(MediaType.TEXT_PLAIN_TYPE))
    assertEquals(HttpStatus.NOT_ACCEPTABLE, notAcceptable.getStatus)

  @Test
  def aFilterRunsOnItsExecutorAndTheDeclarationContinuesWithAnd(): Unit =
    val audited = exchange(HttpRequest.GET[Any]("/audit/1"))
    assertEquals("true", audited.header("X-Audited"))
    assertNotEquals("audited on none", audited.body())
    assertFalse(audited.body().contains("EventLoop"), audited.body())

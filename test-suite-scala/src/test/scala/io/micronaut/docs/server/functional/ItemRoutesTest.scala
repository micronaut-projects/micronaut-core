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
import io.micronaut.http.HttpMethod
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpStatus
import io.micronaut.http.MediaType
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.annotation.Client
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@MicronautTest
@Property(name = "spec.name", value = "ItemRoutesTest")
class ItemRoutesTest(@Client("/") client: HttpClient):

  private def http = client.toBlocking

  private def fails(request: HttpRequest[?]): HttpStatus =
    assertThrows(classOf[HttpClientResponseException], () => http.exchange(request)).getStatus

  @Test
  def itemsAreCreatedReadAndDeleted(): Unit =
    val created = http.exchange(HttpRequest.POST("/items", Item(0, "pen")), classOf[Item])
    assertEquals(HttpStatus.CREATED, created.getStatus)
    val id = created.body().id

    assertEquals(Item(id, "pen"), http.retrieve(HttpRequest.GET[Any](s"/items/$id"), classOf[Item]))
    assertEquals("pen", http.retrieve(s"/items/$id/name"))
    assertEquals(s"touched $id with PATCH", http.retrieve(HttpRequest.PATCH(s"/items/$id/touch", "")))
    assertEquals(s"touched $id with PUT", http.retrieve(HttpRequest.PUT(s"/items/$id/touch", "")))
    assertTrue(http.retrieve("/items/count").toInt >= 1)

    assertEquals(HttpStatus.NO_CONTENT, http.exchange(HttpRequest.DELETE[Any](s"/items/$id")).getStatus)
    assertEquals(HttpStatus.NOT_FOUND, fails(HttpRequest.GET[Any](s"/items/$id")))

  @Test
  def aCustomMethodAndANullableBody(): Unit =
    assertEquals("items: PROPFIND", http.retrieve(HttpRequest.create[Any](HttpMethod.CUSTOM, "/items", "PROPFIND")))
    val empty = HttpRequest.POST[Any]("/items/optional", null).contentType(MediaType.APPLICATION_JSON_TYPE)
    assertEquals(HttpStatus.NO_CONTENT, http.exchange(empty).getStatus)
    assertEquals(HttpStatus.CREATED, http.exchange(HttpRequest.POST("/items/optional", Item(0, "cup"))).getStatus)

  @Test
  def aDecodedBodyHandledAsynchronously(): Unit =
    val created = http.exchange(HttpRequest.POST("/items/async", Item(0, "mug")), classOf[Item])
    assertEquals(HttpStatus.CREATED, created.getStatus)
    assertEquals("mug", created.body().name)

  @Test
  def anImplicitHeadRouteAndAMethodNotAllowed(): Unit =
    val item = http.retrieve(HttpRequest.POST("/items", Item(0, "book")), classOf[Item])
    assertEquals(HttpStatus.OK, http.exchange(HttpRequest.HEAD(s"/items/${item.id}")).getStatus)
    assertEquals(HttpStatus.METHOD_NOT_ALLOWED, fails(HttpRequest.PATCH(s"/items/${item.id}", "")))

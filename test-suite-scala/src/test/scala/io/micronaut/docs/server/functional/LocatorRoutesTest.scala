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
import io.micronaut.http.HttpStatus
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.annotation.Client
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

@MicronautTest
@Property(name = "spec.name", value = "LocatorRoutesTest")
class LocatorRoutesTest(@Client("/") client: HttpClient):

  @Test
  def theRoutesOfTheLocatedTargetAnswer(): Unit =
    val http = client.toBlocking
    def fails(request: HttpRequest[?]): HttpStatus =
      assertThrows(classOf[HttpClientResponseException], () => http.retrieve(request)).getStatus

    for prefix <- List("/shops", "/remote-shops") do
      assertEquals("north", http.retrieve(s"$prefix/north"))
      assertEquals("coffee", http.retrieve(s"$prefix/north/items/1"))
      assertEquals("juice", http.retrieve(s"$prefix/south/items/0"))
      assertEquals(HttpStatus.NOT_FOUND, fails(HttpRequest.GET[Any](s"$prefix/west/items/0")))
      assertEquals(HttpStatus.METHOD_NOT_ALLOWED, fails(HttpRequest.DELETE[Any](s"$prefix/north/items/0")))

    // the routes the function chose for the located shop
    assertEquals("coffee", http.retrieve("/archived-shops/north/items/1"))
    assertEquals("juice", http.retrieve("/archived-shops/south/item"))
    assertEquals(HttpStatus.NOT_FOUND, fails(HttpRequest.GET[Any]("/archived-shops/south/items/0")))

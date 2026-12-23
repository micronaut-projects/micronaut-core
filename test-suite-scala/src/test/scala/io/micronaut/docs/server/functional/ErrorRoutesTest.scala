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
import io.micronaut.core.`type`.Argument
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpStatus
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.annotation.Client
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

import scala.jdk.CollectionConverters.*

@MicronautTest
@Property(name = "spec.name", value = "ErrorRoutesTest")
class ErrorRoutesTest(@Client("/") client: HttpClient):

  private def fails(request: HttpRequest[?]): HttpClientResponseException =
    assertThrows(classOf[HttpClientResponseException], () => client.toBlocking.retrieve(request))

  private def body(error: HttpClientResponseException): Map[String, String] =
    error.getResponse.getBody(Argument.mapOf(classOf[String], classOf[String])).orElseThrow().asScala.toMap

  @Test
  def aGlobalErrorRoute(): Unit =
    val error = fails(HttpRequest.GET[Any]("/orders/5"))
    assertEquals(HttpStatus.NOT_FOUND, error.getStatus)
    assertEquals(Map("error" -> "No order 5"), body(error))

  @Test
  def aGlobalStatusRoute(): Unit =
    val error = fails(HttpRequest.GET[Any]("/nothing/here"))
    assertEquals(HttpStatus.NOT_FOUND, error.getStatus)
    assertEquals(Map("error" -> "Nothing at /nothing/here"), body(error))

  @Test
  def theErrorRoutesOfAGroupAreLocalToItsRoutes(): Unit =
    assertEquals("ordered 2", client.toBlocking.retrieve(HttpRequest.POST("/checkout/2", "")))

    val invalid = fails(HttpRequest.POST("/checkout/0", ""))
    assertEquals(HttpStatus.BAD_REQUEST, invalid.getStatus)
    assertEquals(Map("invalid" -> "quantity must be positive"), body(invalid))

    val conflict = fails(HttpRequest.POST("/checkout/11", ""))
    assertEquals(HttpStatus.CONFLICT, conflict.getStatus)
    assertEquals(Map("conflict" -> "not enough stock"), body(conflict))

    // the error route of the group does not answer for a route outside of it
    val outside = fails(HttpRequest.GET[Any]("/pricing/0"))
    assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, outside.getStatus)

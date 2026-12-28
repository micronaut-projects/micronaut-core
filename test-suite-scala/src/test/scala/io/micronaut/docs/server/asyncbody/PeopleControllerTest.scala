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
package io.micronaut.docs.server.asyncbody

import io.micronaut.context.annotation.Property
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
@Property(name = "spec.name", value = "PeopleControllerTest")
@Property(name = "micronaut.server.max-request-buffer-size", value = "262144")
class PeopleControllerTest(@Client("/") client: HttpClient):

  private val bufferLimit = 256 * 1024

  private def post(uri: String, body: String, contentType: MediaType): String =
    client.toBlocking.retrieve(HttpRequest.POST(uri, body).contentType(contentType))

  private def failure(uri: String, body: String, contentType: MediaType): HttpStatus =
    assertThrows(classOf[HttpClientResponseException], () => post(uri, body, contentType)).getStatus

  @Test
  def decodesTheBody(): Unit =
    val response = client.toBlocking.exchange(
      HttpRequest.POST("/people", """{"name":"Fred","age":45}""").contentType(MediaType.APPLICATION_JSON_TYPE),
      classOf[Person]
    )
    assertEquals(HttpStatus.CREATED, response.getStatus)
    assertEquals(Person("Fred", 45), response.body())

  @Test
  def aMalformedBodyIsABadRequest(): Unit =
    assertEquals(HttpStatus.BAD_REQUEST, failure("/people", """{"name":""", MediaType.APPLICATION_JSON_TYPE))

  @Test
  def aBodyLargerThanTheBufferLimitIsTooLarge(): Unit =
    val json = s"""{"name":"${"x" * (4 * bufferLimit)}","age":45}"""
    assertEquals(HttpStatus.REQUEST_ENTITY_TOO_LARGE, failure("/people", json, MediaType.APPLICATION_JSON_TYPE))

  @Test
  def importsTheElementsOfAJsonArray(): Unit =
    val array = (0 until 2000)
      .map(i => s"""{"name":"${"x" * 1000}$i","age":$i}""")
      .mkString("[", ",", "]")
    // the limit applies to each element, not to the whole body
    assertTrue(array.length > 4 * bufferLimit)
    assertEquals("Imported 2000", post("/people/import", array, MediaType.APPLICATION_JSON_TYPE))

  @Test
  def importsTheElementsOfAJsonStream(): Unit =
    val stream = "{\"name\":\"Fred\",\"age\":45}\n{\"name\":\"Wilma\",\"age\":40}\n"
    assertEquals("Imported 2", post("/people/import", stream, MediaType.APPLICATION_JSON_STREAM_TYPE))

  @Test
  def aFilterReadsACopyAndTheControllerReadsTheBody(): Unit =
    assertEquals("Received Hello Fred", post("/messages", "Hello Fred", MediaType.TEXT_PLAIN_TYPE))
    assertEquals(HttpStatus.BAD_REQUEST, failure("/messages", "Buy spam", MediaType.TEXT_PLAIN_TYPE))

  @Test
  def readsTheBodyAsText(): Unit =
    assertEquals("Received 9 characters", post("/people/notes", "Call Fred", MediaType.TEXT_PLAIN_TYPE))

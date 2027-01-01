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
@Property(name = "spec.name", value = "RespondRoutesTest")
class RespondRoutesTest(@Client("/") client: HttpClient):

  @Test
  def theRoutesAnswerWithoutAHandler(): Unit =
    val http = client.toBlocking
    val ping = http.exchange(HttpRequest.GET[Any]("/ping"), classOf[String])
    assertEquals("pong", ping.body())
    assertEquals("max-age=60", ping.getHeaders.get("Cache-Control"))
    // the client follows the redirect
    assertEquals("pong", http.retrieve("/old-ping"))
    assertEquals("visit 1", http.retrieve("/visits"))
    assertEquals("visit 2", http.retrieve("/visits"))
    assertEquals("Hello World", http.retrieve("/greetings/World"))
    val gone = assertThrows(classOf[HttpClientResponseException], () =>
      http.retrieve(HttpRequest.POST("/legacy/webhook", "{}")))
    assertEquals(HttpStatus.GONE, gone.getStatus)

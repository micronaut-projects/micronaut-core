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
import io.micronaut.http.MediaType
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.annotation.Client
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

@MicronautTest
@Property(name = "spec.name", value = "StreamRoutesTest")
class StreamRoutesTest(@Client("/") client: HttpClient):

  private def http = client.toBlocking

  private def message(message: String): HttpRequest[String] =
    HttpRequest.POST("/messages", message)
      .contentType(MediaType.TEXT_PLAIN_TYPE)
      .accept(MediaType.APPLICATION_JSON_TYPE, MediaType.TEXT_EVENT_STREAM_TYPE)

  @Test
  def theRoutesStreamTheirResponses(): Unit =
    assertEquals("id: 3\ndata: 3\n\nid: 2\ndata: 2\n\nid: 1\ndata: 1\n\n", http.retrieve("/countdown/3"))
    assertEquals("data: tick 1\n\ndata: tick 2\n\ndata: tick 3\n\n", http.retrieve("/ticks"))
    assertEquals("data: a\n\ndata: b\n\n", http.retrieve(HttpRequest.POST("/words", "a b").contentType(MediaType.TEXT_PLAIN_TYPE)))
    assertEquals("[1,2,3]", http.retrieve("/numbers"))

  @Test
  def anErrorBeforeTheFirstEventIsAnsweredByTheErrorRoutesAndAfterItAsAnEvent(): Unit =
    assertEquals("data: order 1 shipped\n\n", http.retrieve("/orders/1/updates"))
    val notFound = assertThrows(classOf[HttpClientResponseException], () => http.retrieve("/orders/2/updates"))
    assertEquals(HttpStatus.NOT_FOUND, notFound.getStatus)
    assertEquals("data: started\n\ndata: done\n\n", http.retrieve("/jobs/1"))
    assertEquals("data: started\n\nevent: error\ndata: the job failed\n\n", http.retrieve("/jobs/2"))

  @Test
  def aReconnectingClientResumesAfterTheLastEventItReceived(): Unit =
    assertEquals("id: 1\nretry: 5000\ndata: item 1\n\nid: 2\ndata: item 2\n\nid: 3\ndata: item 3\n\n", http.retrieve("/feed"))
    assertEquals(
      "id: 2\nretry: 5000\ndata: item 2\n\nid: 3\ndata: item 3\n\n",
      http.retrieve(HttpRequest.GET[Any]("/feed").header("Last-Event-ID", "1"))
    )

  @Test
  def aHandlerRespondsInsteadOfStreaming(): Unit =
    val notified = http.exchange(message("notify"), classOf[String])
    assertEquals(HttpStatus.ACCEPTED, notified.getStatus)
    assertEquals("s-1", notified.getHeaders.get("Session-Id"))
    assertEquals("""{"result":"pong"}""", http.retrieve(message("ping")))
    assertEquals("data: received hello\n\n", http.retrieve(message("hello")))
    // a client that accepts only JSON
    val jsonOnly = HttpRequest.POST("/messages", "ping")
      .contentType(MediaType.TEXT_PLAIN_TYPE)
      .accept(MediaType.APPLICATION_JSON_TYPE)
    assertEquals("""{"result":"pong"}""", http.retrieve(jsonOnly))

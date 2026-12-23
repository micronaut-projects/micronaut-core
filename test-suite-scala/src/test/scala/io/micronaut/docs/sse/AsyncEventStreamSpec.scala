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
package io.micronaut.docs.sse

import io.micronaut.context.annotation.Property
import io.micronaut.http.HttpRequest
import io.micronaut.http.MediaType
import io.micronaut.http.client.StreamingHttpClient
import io.micronaut.http.client.annotation.Client
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.TimeUnit
import scala.jdk.CollectionConverters.*

@Property(name = "spec.name", value = "AsyncEventStreamSpec")
@MicronautTest
class AsyncEventStreamSpec(@Client("/") httpClient: StreamingHttpClient):

  @Test
  def readEventsAsTheyArrive(): Unit =
    // tag::async[]
    val client = httpClient.toAsyncStreaming // <1>
    val request = HttpRequest.POST("/mcp", """{"method":"ping"}""")
      .contentType(MediaType.APPLICATION_JSON_TYPE)
      .accept(MediaType.APPLICATION_JSON_TYPE, MediaType.TEXT_EVENT_STREAM_TYPE)
    val messages = ConcurrentLinkedQueue[String]()

    val sessionId = client.exchangeEventStream(request, classOf[String]) // <2>
      .thenCompose { response =>
        response.body() // <3>
          .forEach { event => // <4>
            messages.add(event.getData)
            CompletableFuture.completedStage(null)
          }
          .thenApply(_ => response.getHeaders.get("Mcp-Session-Id")) // <5>
      }
    // end::async[]

    assertEquals("abc-123", sessionId.toCompletableFuture.get(10, TimeUnit.SECONDS))
    assertEquals(List("progress", "done"), messages.asScala.toList)

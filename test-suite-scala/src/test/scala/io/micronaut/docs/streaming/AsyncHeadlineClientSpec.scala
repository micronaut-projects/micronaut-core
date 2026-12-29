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
package io.micronaut.docs.streaming

import io.micronaut.http.HttpRequest
import io.micronaut.http.client.AsyncStreamingHttpClient
import io.micronaut.http.client.annotation.Client
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

import java.util.concurrent.TimeUnit

@MicronautTest
class AsyncHeadlineClientSpec(
    headlineClient: AsyncHeadlineClient,
    @Client("/") client: AsyncStreamingHttpClient
):

  @Test
  def declarativeClient(): Unit =
    // tag::declarative[]
    val headlines = headlineClient.streamHeadlines() // <1>
      .toCompletableFuture.get(10, TimeUnit.SECONDS)
    val first = headlines.next() // <2>
      .toCompletableFuture.get(10, TimeUnit.SECONDS)
    headlines.close() // <3>
    // end::declarative[]

    assertTrue(first.orElseThrow().text.startsWith("Latest Headline"))

  @Test
  def asyncStreamingClient(): Unit =
    // tag::async[]
    val first = client.jsonStream(HttpRequest.GET[Any]("/streaming/headlines"), classOf[Headline]) // <1>
      .thenCompose { headlines =>
        headlines.next() // <2>
          .whenComplete((_, _) => headlines.close()) // <3>
      }
    // end::async[]

    assertTrue(first.toCompletableFuture.get(10, TimeUnit.SECONDS).orElseThrow().text.startsWith("Latest Headline"))

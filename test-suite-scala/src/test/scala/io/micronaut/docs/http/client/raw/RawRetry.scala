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
package io.micronaut.docs.http.client.raw

// tag::imports[]
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import io.micronaut.http.body.CloseableByteBody
import io.micronaut.http.client.AsyncRawHttpClient
import io.micronaut.http.client.RawRequestOptions
import io.micronaut.http.client.exceptions.UnprocessedRequestException

import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException
import java.util.concurrent.CompletionStage
import scala.jdk.OptionConverters.*
// end::imports[]

// tag::class[]
class RawRetry(primary: AsyncRawHttpClient, fallback: AsyncRawHttpClient):

  private val options = RawRequestOptions.proxy().toBuilder
    .readIdleTimeout(Duration.ofMinutes(5)) // <1>
    .returnUnsentBody(true) // <2>
    .build()

  def exchange(request: HttpRequest[?], body: CloseableByteBody): CompletionStage[HttpResponse[?]] =
    primary.exchange(request, body, options)
      .handle[CompletionStage[HttpResponse[?]]] { (response, error) =>
        val cause = error match
          case e: CompletionException => e.getCause
          case e => e
        val unsent = cause match
          case e: UnprocessedRequestException => e.takeUnsentBody().toScala // <3>
          case _ => None
        unsent match
          case Some(unsentBody) => fallback.exchange(request, unsentBody, options) // <4>
          case None if cause == null => CompletableFuture.completedFuture(response)
          case None => CompletableFuture.failedFuture(cause)
      }
      .thenCompose(identity)
// end::class[]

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

import io.micronaut.context.annotation.Requires
// tag::imports[]
import io.micronaut.http.HttpResponse
import io.micronaut.http.MediaType
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Post
import io.micronaut.http.body.AsyncRequestBody

import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
// end::imports[]

@Requires(property = "spec.name", value = "PeopleControllerTest")
// tag::class[]
@Controller("/people")
class PeopleController:

  private val people = ConcurrentLinkedQueue[Person]()
// end::class[]

  // tag::body[]
  @Post
  def save(body: AsyncRequestBody): CompletionStage[HttpResponse[Person]] = // <1>
    body.body(classOf[Person]) // <2>
      .thenCompose(store) // <3>
      .thenApply(person => HttpResponse.created(person))
  // end::body[]

  // tag::elements[]
  @Post(uri = "/import", consumes = Array(MediaType.APPLICATION_JSON, MediaType.APPLICATION_JSON_STREAM)) // <1>
  def importPeople(body: AsyncRequestBody): CompletionStage[String] =
    val count = AtomicInteger()
    body.elements(classOf[Person]) // <2>
      .forEach(person => store(person).thenRun(() => count.incrementAndGet())) // <3>
      .thenApply(_ => s"Imported $count") // <4>
  // end::elements[]

  // tag::text[]
  @Post(uri = "/notes", consumes = Array(MediaType.TEXT_PLAIN))
  def note(body: AsyncRequestBody): CompletionStage[String] =
    body.text() // <1>
      .thenApply(text => s"Received ${text.length} characters")
  // end::text[]

  // tag::store[]
  private def store(person: Person): CompletionStage[Person] =
    people.add(person) // e.g. an asynchronous database call
    CompletableFuture.completedFuture(person)
  // end::store[]
// tag::endclass[]
// end::endclass[]

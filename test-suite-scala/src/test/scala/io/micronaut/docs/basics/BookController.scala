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
package io.micronaut.docs.basics

import io.micronaut.context.annotation.Requires
import io.micronaut.http.HttpStatus
import io.micronaut.http.MediaType
import io.micronaut.http.annotation.Body
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Post
import io.micronaut.http.annotation.Status

@Requires(property = "spec.name", value = "BookControllerSpec")
@Controller("/amazon")
class BookController:

  @Post(value = "/book/{title}", consumes = Array(MediaType.APPLICATION_JSON, MediaType.APPLICATION_FORM_URLENCODED))
  @Status(HttpStatus.CREATED)
  def save(title: String): Book =
    Book(title)

  @Post(value = "/review", consumes = Array(MediaType.APPLICATION_FORM_URLENCODED), produces = Array(MediaType.TEXT_PLAIN))
  def review(@Body form: String): String =
    form

/*
 * Copyright 2017-2027 original authors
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

// tag::class[]
import com.fasterxml.jackson.annotation.JsonProperty
import io.micronaut.core.annotation.Introspected

import scala.annotation.meta.field

@Introspected
case class BookReview(@(JsonProperty @field)("book_title") title: String, rating: Int)
// end::class[]

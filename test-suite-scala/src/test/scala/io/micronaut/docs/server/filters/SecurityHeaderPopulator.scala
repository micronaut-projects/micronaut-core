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
package io.micronaut.docs.server.filters

import io.micronaut.context.annotation.Requires
// tag::imports[]
import io.micronaut.http.HttpHeaderEntry
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import io.micronaut.http.server.filter.ResponseHeaderPopulator
import jakarta.inject.Singleton

import java.util.List as JList
// end::imports[]

@Requires(property = "spec.filter", value = "SecurityHeaderPopulator")
// tag::clazz[]
@Singleton // <1>
class SecurityHeaderPopulator extends ResponseHeaderPopulator:

  override def findHttpHeaders(request: HttpRequest[?], response: HttpResponse[?]): JList[HttpHeaderEntry] = // <2>
    JList.of(HttpHeaderEntry("X-Content-Type-Options", "nosniff")) // <3>
// end::clazz[]

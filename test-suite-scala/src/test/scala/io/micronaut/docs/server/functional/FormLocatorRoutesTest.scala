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
import io.micronaut.http.MediaType
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.annotation.Client
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

@MicronautTest
@Property(name = "spec.name", value = "FormLocatorRoutesTest")
class FormLocatorRoutesTest(@Client("/") client: HttpClient):

  @Test
  def theLocatorAndTheLocatedRouteReadTheForm(): Unit =
    val http = client.toBlocking
    val form = HttpRequest.POST("/carts/items", "customer=ann&item=tea").contentType(MediaType.APPLICATION_FORM_URLENCODED_TYPE)
    assertEquals("ann added tea", http.retrieve(form))
    // not a form: located with the empty form
    assertEquals("guest", http.retrieve("/carts"))

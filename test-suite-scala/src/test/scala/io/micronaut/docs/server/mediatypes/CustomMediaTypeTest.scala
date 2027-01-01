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
package io.micronaut.docs.server.mediatypes

import io.micronaut.context.ApplicationContext
import io.micronaut.http.HttpRequest
import io.micronaut.http.MediaType
import io.micronaut.http.client.HttpClient
import io.micronaut.runtime.server.EmbeddedServer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

import java.util.Map as JMap

class CustomMediaTypeTest:

  @Test
  def theDeclarativeClientWritesAndReadsYaml(): Unit =
    val server = ApplicationContext.run(classOf[EmbeddedServer], JMap.of[String, Object]("spec.name", "CustomMediaTypeTest"))
    try
      val book = Book("The Stand", 1000)

      assertEquals(book, server.getApplicationContext.getBean(classOf[BookClient]).save(book))
    finally
      server.stop()

  @Test
  def theServerReadsAndWritesYaml(): Unit =
    val server = ApplicationContext.run(classOf[EmbeddedServer], JMap.of[String, Object]("spec.name", "CustomMediaTypeTest"))
    val client = server.getApplicationContext.createBean(classOf[HttpClient], server.getURL)
    try
      val response = client.toBlocking.exchange(
        HttpRequest.POST("/books", "title: The Stand\npages: 1000\n")
          .contentType(MediaType.APPLICATION_YAML_TYPE)
          .accept(MediaType.APPLICATION_YAML_TYPE),
        classOf[String]
      )

      assertEquals(MediaType.APPLICATION_YAML_TYPE, response.getContentType.get)
      assertEquals("---\ntitle: \"The Stand\"\npages: 1000\n", response.body())
    finally
      client.stop()
      server.stop()

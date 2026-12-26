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

import io.micronaut.context.ApplicationContext
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpStatus
import io.micronaut.http.MediaType
import io.micronaut.http.client.BlockingHttpClient
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.runtime.server.EmbeddedServer
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

import java.nio.file.Files
import java.nio.file.Path
import java.util.List as JList
import scala.jdk.CollectionConverters.*
import scala.util.Using

class BodyRoutesTest:

  private def withServer(uploads: Path)(test: (EmbeddedServer, BlockingHttpClient) => Unit): Unit =
    val properties = Map[String, Object](
      "spec.name" -> "BodyRoutesTest",
      "uploads.directory" -> uploads.toString
    ).asJava
    Using.resource(ApplicationContext.run(classOf[EmbeddedServer], properties)) { server =>
      Using.resource(server.getApplicationContext.createBean(classOf[HttpClient], server.getURL)) { client =>
        test(server, client.toBlocking)
      }
    }

  @Test
  def aDecodedBody(@TempDir uploads: Path): Unit =
    withServer(uploads) { (_, http) =>
      val response = http.exchange(HttpRequest.POST("/async/items", Item(0, "lamp")), classOf[Item])
      assertEquals(HttpStatus.CREATED, response.getStatus)
      assertEquals("lamp", response.body().name)
    }

  @Test
  def theElementsOfAJsonArray(@TempDir uploads: Path): Unit =
    withServer(uploads) { (server, http) =>
      val items = server.getApplicationContext.getBean(classOf[ItemRepository])
      val response = http.exchange(
        HttpRequest.POST("/async/items/import", JList.of(Item(101, "a"), Item(102, "b"), Item(103, "c")))
      )
      assertEquals(HttpStatus.ACCEPTED, response.getStatus)
      assertEquals("b", items.find(102).name)
    }

  @Test
  def boundedText(@TempDir uploads: Path): Unit =
    withServer(uploads) { (_, http) =>
      def note(text: String): String =
        http.retrieve(HttpRequest.POST("/async/notes", text).contentType(MediaType.TEXT_PLAIN_TYPE))
      assertEquals("received 5 characters", note("hello"))
      val tooLarge = assertThrows(classOf[HttpClientResponseException], () => note("x" * 2048))
      assertEquals(HttpStatus.REQUEST_ENTITY_TOO_LARGE, tooLarge.getStatus)
    }

  @Test
  def aBodyWrittenToAFile(@TempDir uploads: Path): Unit =
    withServer(uploads) { (_, http) =>
      val content = Array.tabulate(100_000)(_.toByte)
      val name = http.retrieve(HttpRequest.PUT("/async/files", content).contentType(MediaType.APPLICATION_OCTET_STREAM_TYPE))
      assertArrayEquals(content, Files.readAllBytes(uploads.resolve(name)))
    }

  @Test
  def aRequestRejectedWithoutReadingTheBody(@TempDir uploads: Path): Unit =
    withServer(uploads) { (_, http) =>
      def request = HttpRequest.POST("/async/guarded", new Array[Byte](10)).contentType(MediaType.APPLICATION_OCTET_STREAM_TYPE)
      val unauthorized = assertThrows(classOf[HttpClientResponseException], () => http.retrieve(request))
      assertEquals(HttpStatus.UNAUTHORIZED, unauthorized.getStatus)
      assertEquals("accepted 10 bytes", http.retrieve(request.header("X-Token", "secret")))
    }

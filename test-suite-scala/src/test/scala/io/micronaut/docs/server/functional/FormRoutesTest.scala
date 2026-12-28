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
import io.micronaut.http.client.multipart.MultipartBody
import io.micronaut.runtime.server.EmbeddedServer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.util.Map as JMap
import scala.util.Using

class FormRoutesTest:

  private def withServer(uploads: Path)(test: BlockingHttpClient => Unit): Unit =
    val properties = JMap.of[String, Object]("spec.name", "FormRoutesTest", "uploads.directory", uploads.toString)
    Using.resource(ApplicationContext.run(classOf[EmbeddedServer], properties)) { server =>
      Using.resource(server.getApplicationContext.createBean(classOf[HttpClient], server.getURL)) { client =>
        test(client.toBlocking)
      }
    }

  @Test
  def aUrlEncodedForm(@TempDir uploads: Path): Unit =
    withServer(uploads) { http =>
      def signup(form: JMap[String, String]): String =
        http.retrieve(HttpRequest.POST("/forms/signup", form).contentType(MediaType.APPLICATION_FORM_URLENCODED_TYPE))
      assertEquals("Welcome Ada, 36", signup(JMap.of("name", "Ada", "age", "36")))
      assertEquals("Welcome Bob, 18", signup(JMap.of("name", "Bob")))
    }

  @Test
  def aCollectedMultipartForm(@TempDir uploads: Path): Unit =
    withServer(uploads) { http =>
      val body = MultipartBody.builder()
        .addPart("name", "Ada")
        .addPart("avatar", "ada.png", MediaType.IMAGE_PNG_TYPE, new Array[Byte](2048))
        .build()
      val answer = http.retrieve(HttpRequest.POST("/forms/profile", body).contentType(MediaType.MULTIPART_FORM_DATA_TYPE))
      assertEquals("Ada sent ada.png, 2048 bytes", answer)
    }

  @Test
  def aStreamedFilePart(@TempDir uploads: Path): Unit =
    withServer(uploads) { http =>
      val content = "line\n" * 10_000
      val body = MultipartBody.builder()
        .addPart("file", "lines.txt", MediaType.TEXT_PLAIN_TYPE, content.getBytes(StandardCharsets.UTF_8))
        .build()
      val response = http.exchange(
        HttpRequest.POST("/forms/upload", body).contentType(MediaType.MULTIPART_FORM_DATA_TYPE),
        classOf[String]
      )
      assertEquals(HttpStatus.CREATED, response.getStatus)
      assertEquals(content, Files.readString(uploads.resolve(response.body())))
    }

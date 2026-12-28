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
package io.micronaut.docs.server.formdata

import io.micronaut.context.annotation.Property
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpStatus
import io.micronaut.http.MediaType
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.annotation.Client
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.http.client.multipart.MultipartBody
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

import java.nio.charset.StandardCharsets

@MicronautTest
@Property(name = "spec.name", value = "ProfileControllerTest")
@Property(name = "micronaut.server.multipart.max-file-size", value = "524288")
class ProfileControllerTest(@Client("/") client: HttpClient):

  private val maxFileSize = 512 * 1024

  @Test
  def readsTheWholeForm(): Unit =
    val body = MultipartBody.builder()
      .addPart("name", "Fred")
      .addPart("age", "30")
      .addPart("avatar", "avatar.png", MediaType.IMAGE_PNG_TYPE, bytes("picture"))
      .build()
    assertEquals("Fred (30) sent avatar.png of 7 bytes", post("/profile/form", body))

    val withoutAge = MultipartBody.builder()
      .addPart("name", "Fred")
      .addPart("avatar", "avatar.png", MediaType.IMAGE_PNG_TYPE, bytes("picture"))
      .build()
    assertEquals("Fred (18) sent avatar.png of 7 bytes", post("/profile/form", withoutAge))

  @Test
  def aMissingFileIsABadRequest(): Unit =
    val body = MultipartBody.builder().addPart("name", "Fred").build()
    assertEquals(HttpStatus.BAD_REQUEST, status("/profile/form", body))

  @Test
  def bindsTheFilesAndFieldsOfTheForm(): Unit =
    val body = MultipartBody.builder()
      .addPart("name", "Fred")
      .addPart("avatar", "avatar.png", MediaType.IMAGE_PNG_TYPE, bytes("picture"))
      .addPart("documents", "cv.pdf", MediaType.APPLICATION_PDF_TYPE, bytes("cv"))
      .addPart("documents", "letter.pdf", MediaType.APPLICATION_PDF_TYPE, bytes("letter"))
      .build()
    assertEquals("Fred sent avatar.png without a cover and 2 documents", post("/profile/arguments", body))

    val withCover = MultipartBody.builder()
      .addPart("name", "Fred")
      .addPart("avatar", "avatar.png", MediaType.IMAGE_PNG_TYPE, bytes("picture"))
      .addPart("cover", "cover.png", MediaType.IMAGE_PNG_TYPE, bytes("cover"))
      .addPart("documents", "cv.pdf", MediaType.APPLICATION_PDF_TYPE, bytes("cv"))
      .build()
    assertEquals("Fred sent avatar.png with cover.png and 1 documents", post("/profile/arguments", withCover))

  @Test
  def aFileLargerThanTheMaximumFileSizeIsTooLarge(): Unit =
    val body = MultipartBody.builder()
      .addPart("name", "Fred")
      .addPart("avatar", "avatar.png", MediaType.IMAGE_PNG_TYPE, new Array[Byte](2 * maxFileSize))
      .addPart("documents", "cv.pdf", MediaType.APPLICATION_PDF_TYPE, bytes("cv"))
      .build()
    assertEquals(HttpStatus.REQUEST_ENTITY_TOO_LARGE, status("/profile/arguments", body))

  @Test
  def streamsAPart(): Unit =
    val body = MultipartBody.builder()
      .addPart("title", "Holiday")
      .addPart("video", "holiday.mp4", MediaType.APPLICATION_OCTET_STREAM_TYPE, new Array[Byte](256 * 1024))
      .build()
    assertEquals("Holiday stored holiday.mp4", post("/profile/video", body))

  @Test
  def aFieldSentAfterAStreamedPartIsABadRequest(): Unit =
    val body = MultipartBody.builder()
      .addPart("video", "holiday.mp4", MediaType.APPLICATION_OCTET_STREAM_TYPE, new Array[Byte](256 * 1024))
      .addPart("title", "Holiday")
      .build()
    assertEquals(HttpStatus.BAD_REQUEST, status("/profile/video", body))

  @Test
  def readsThePartsOneByOne(): Unit =
    val body = MultipartBody.builder()
      .addPart("name", "Fred")
      .addPart("avatar", "avatar.png", MediaType.IMAGE_PNG_TYPE, bytes("picture"))
      .addPart("age", "30")
      .build()
    assertEquals("name=Fred, avatar stored, age=30, ", post("/profile/parts", body))

  @Test
  def aFilterReadsTheFormBeforeTheController(): Unit =
    val accepted = MultipartBody.builder()
      .addPart("name", "Fred")
      .addPart("terms", "true")
      .addPart("avatar", "avatar.png", MediaType.IMAGE_PNG_TYPE, bytes("picture"))
      .build()
    assertEquals("Welcome Fred, your avatar has 7 bytes", post("/signup", accepted))

    val refused = MultipartBody.builder()
      .addPart("name", "Fred")
      .addPart("avatar", "avatar.png", MediaType.IMAGE_PNG_TYPE, bytes("picture"))
      .build()
    assertEquals(HttpStatus.BAD_REQUEST, status("/signup", refused))

  private def post(uri: String, body: MultipartBody): String =
    client.toBlocking.retrieve(HttpRequest.POST(uri, body).contentType(MediaType.MULTIPART_FORM_DATA_TYPE))

  private def status(uri: String, body: MultipartBody): HttpStatus =
    assertThrows(classOf[HttpClientResponseException], () => post(uri, body)).getStatus

  private def bytes(text: String): Array[Byte] = text.getBytes(StandardCharsets.UTF_8)

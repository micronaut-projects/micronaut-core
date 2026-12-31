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
package io.micronaut.docs.server.filters.bodybuffer

import io.micronaut.context.annotation.Property
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpStatus
import io.micronaut.http.MediaType
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.annotation.Client
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.HexFormat

@Property(name = "spec.name", value = "ChecksumFilterSpec")
@MicronautTest
class ChecksumFilterSpec(@Client("/") client: HttpClient):

  private def upload(body: String, checksum: String): String =
    client.toBlocking.retrieve(
      HttpRequest.POST("/checksum", body)
        .contentType(MediaType.TEXT_PLAIN_TYPE)
        .header("X-Content-SHA256", checksum)
    )

  @Test
  def theFilterReadsTheBodyAndTheControllerReadsItAgain(): Unit =
    val body = "x" * (256 * 1024)
    assertEquals(s"Received ${body.length} characters", upload(body, sha256(body)))

  @Test
  def aMismatchIsRejected(): Unit =
    val e = assertThrows(classOf[HttpClientResponseException], () => upload("hello", "wrong"))
    assertEquals(HttpStatus.BAD_REQUEST, e.getStatus)

  private def sha256(text: String): String =
    HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)))

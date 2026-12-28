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
package io.micronaut.docs.http.client.raw

import io.micronaut.context.annotation.Property
import io.micronaut.context.annotation.Requires
import io.micronaut.core.io.buffer.ByteArrayBufferFactory
import io.micronaut.core.io.socket.SocketUtils
import io.micronaut.http.ByteBodyHttpResponse
import io.micronaut.http.HttpMethod
import io.micronaut.http.HttpRequest
import io.micronaut.http.MediaType
import io.micronaut.http.annotation.Body
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Post
import io.micronaut.http.body.ByteBodyFactory
import io.micronaut.http.client.AsyncRawHttpClient
import io.micronaut.runtime.server.EmbeddedServer
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

import java.net.URI
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit
import scala.util.Using

@MicronautTest
@Property(name = "spec.name", value = "RawRetryTest")
class RawRetryTest(server: EmbeddedServer):

  @Test
  def theBodyGoesToTheFallbackWhenThePrimaryIsDown(): Unit =
    Using.Manager { use =>
      val primary = use(AsyncRawHttpClient.create(URI.create(s"http://127.0.0.1:${SocketUtils.findAvailableTcpPort()}")))
      val fallback = use(AsyncRawHttpClient.create(server.getURI))
      val factory = ByteBodyFactory.createDefault(ByteArrayBufferFactory.INSTANCE)
      val request = HttpRequest.create[Any](HttpMethod.POST, "/raw-retry/echo").contentType(MediaType.TEXT_PLAIN_TYPE)
      val response = RawRetry(primary, fallback)
        .exchange(request, factory.copyOf("hello", StandardCharsets.UTF_8))
        .toCompletableFuture.get(10, TimeUnit.SECONDS)
      assertEquals(200, response.code())
      val raw = use(response.asInstanceOf[ByteBodyHttpResponse[?]])
      val bytes = use(raw.byteBody().buffer().get(10, TimeUnit.SECONDS))
      assertEquals("hello", bytes.toString(StandardCharsets.UTF_8))
    }.get

@Requires(property = "spec.name", value = "RawRetryTest")
@Controller("/raw-retry")
class EchoController:

  @Post(uri = "/echo", processes = Array("text/plain"))
  def echo(@Body body: String): String = body

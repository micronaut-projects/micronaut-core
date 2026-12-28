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
import io.micronaut.core.io.socket.SocketUtils
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpStatus
import io.micronaut.http.MediaType
import io.micronaut.http.client.BlockingHttpClient
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.http.cookie.Cookie
import io.micronaut.runtime.server.EmbeddedServer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

import java.net.URI
import java.util.Map as JMap
import scala.util.Using

class ConditionRoutesTest:

  private val managementPort: Integer = SocketUtils.findAvailableTcpPort()
  private val server = ApplicationContext.run(
    classOf[EmbeddedServer],
    JMap.of[String, Object]("spec.name", "ConditionRoutesTest", "management.port", managementPort)
  )
  private val client = server.getApplicationContext.createBean(classOf[HttpClient], server.getURL)
  private val http: BlockingHttpClient = client.toBlocking

  @AfterEach
  def stop(): Unit =
    client.close()
    server.close()

  private def get(uri: String, headers: (String, String)*): String =
    http.retrieve(headers.foldLeft(HttpRequest.GET[Any](uri))((request, header) => request.header(header._1, header._2)))

  private def failure(call: => String): HttpStatus =
    assertThrows(classOf[HttpClientResponseException], () => call).getStatus

  @Test
  def aConditionSelectsTheRoute(): Unit =
    assertEquals("search", get("/search"))
    assertEquals("beta search", get("/search", "X-Beta" -> "on"))
    assertEquals("beta search", get("/search?beta=true"))

  @Test
  def aConstraintOnThePathVariables(): Unit =
    assertEquals("stock of north", get("/shops/north/stock"))
    assertEquals(HttpStatus.NOT_FOUND, failure(get("/shops/west/stock")))
    assertEquals("item 5", get("/items/5"))
    assertEquals("item named lamp", get("/items/lamp"))
    assertEquals("item named -1", get("/items/-1"))

  @Test
  def declarativeConditionsAndMatchers(): Unit =
    assertEquals("download app.zip", get("/downloads/app.zip", "X-Channel" -> "Canary"))
    assertEquals(
      "download app.zip",
      http.retrieve(HttpRequest.GET[Any]("/downloads/app.zip").cookie(Cookie.of("channel", "beta")))
    )
    // the address of the peer, not a forwarded one
    assertEquals("download app.zip", get("/downloads/app.zip", "X-Channel" -> "beta", "X-Forwarded-For" -> "203.0.113.9"))
    assertEquals(HttpStatus.NOT_FOUND, failure(get("/downloads/app.zip")))
    assertEquals(HttpStatus.NOT_FOUND, failure(get("/downloads/app.txt", "X-Channel" -> "beta")))

  @Test
  def aConditionOnTheBodySelectsTheRoute(): Unit =
    def order(kind: String, id: Int): String =
      http.retrieve(HttpRequest.POST("/orders", JMap.of("kind", kind, "id", id)))
    def imports(text: String): String =
      http.retrieve(HttpRequest.POST("/imports", text).contentType(MediaType.TEXT_PLAIN_TYPE))
    def payment(customer: String): String =
      http.retrieve(HttpRequest.POST("/payments", JMap.of("customer", customer)))

    assertEquals("express order 1", order("express", 1))
    assertEquals("order 2", order("standard", 2))
    assertEquals("csv import", imports("id,name\n1,lamp"))
    assertEquals(HttpStatus.NOT_FOUND, failure(imports("name,id")))
    assertEquals(HttpStatus.NOT_FOUND, failure(imports("id," + "x" * 2048)))
    assertEquals("payment of alice", payment("alice"))
    assertEquals(HttpStatus.NOT_FOUND, failure(payment("bob")))

  @Test
  def aFilterReadsTheAttributesOfTheRoute(): Unit =
    assertEquals("daily report", get("/reports/daily", "X-Role" -> "auditor"))
    assertEquals(HttpStatus.FORBIDDEN, failure(get("/reports/salaries", "X-Role" -> "auditor")))
    assertEquals("salaries", get("/reports/salaries", "X-Role" -> "admin"))

  @Test
  def aRouteOnAnotherPort(): Unit =
    assertEquals(HttpStatus.NOT_FOUND, failure(get("/management/health")))
    Using.resource(HttpClient.create(URI.create(s"http://${server.getHost}:$managementPort").toURL)) { management =>
      assertEquals("UP", management.toBlocking.retrieve("/management/health"))
    }

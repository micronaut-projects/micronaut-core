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
package io.micronaut.docs.server.callbacks

import io.micronaut.context.annotation.Property
import io.micronaut.http.HttpRequest
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.annotation.Client
import io.micronaut.runtime.server.EmbeddedServer
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit
import scala.util.Using

@MicronautTest
@Property(name = "spec.name", value = "ReportRoutesTest")
class ReportRoutesTest(server: EmbeddedServer, reports: Reports, @Client("/") client: HttpClient):

  @Test
  def theRouteSeesTheOutcomeAndTheAbandonment(): Unit =
    reports.generate("1").complete("report 1")
    assertEquals("report 1", client.toBlocking.retrieve(HttpRequest.GET[Any]("/reports/1")))
    assertEquals(None, reports.outcome("1").get(10, TimeUnit.SECONDS))

    val report = reports.generate("2")
    Using.resource(Socket(server.getHost, server.getPort)) { socket =>
      val out = socket.getOutputStream
      out.write("GET /reports/2 HTTP/1.1\r\nHost: localhost\r\n\r\n".getBytes(StandardCharsets.US_ASCII))
      out.flush()
      val deadline = System.currentTimeMillis() + 10_000
      while report.getNumberOfDependents == 0 && System.currentTimeMillis() < deadline do
        Thread.sleep(20)
    }
    // the client went away: the work is cancelled, and the outcome is the closed connection
    assertTrue(reports.outcome("2").get(10, TimeUnit.SECONDS).isDefined)
    assertTrue(report.isCancelled)

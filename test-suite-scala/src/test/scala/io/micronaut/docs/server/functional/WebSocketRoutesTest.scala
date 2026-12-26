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
import io.micronaut.runtime.server.EmbeddedServer
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

import java.net.URI
import java.net.http.HttpClient
import java.net.http.WebSocket
import java.net.http.WebSocketHandshakeException
import java.util.concurrent.CompletionStage
import java.util.concurrent.ExecutionException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import scala.util.Using

@MicronautTest
@Property(name = "spec.name", value = "WebSocketRoutesTest")
class WebSocketRoutesTest(server: EmbeddedServer):

  /** Connects, runs the test, and closes the connection. */
  private def withConnection(path: String, token: Option[String] = None)(test: (WebSocket, Messages) => Unit): Unit =
    Using.resource(HttpClient.newHttpClient()) { http =>
      val messages = Messages()
      val builder = http.newWebSocketBuilder()
      token.foreach(builder.header("X-Token", _))
      val ws = builder.buildAsync(URI.create(s"ws://localhost:${server.getPort}$path"), messages).get(5, TimeUnit.SECONDS)
      test(ws, messages)
      ws.sendClose(WebSocket.NORMAL_CLOSURE, "done").get(5, TimeUnit.SECONDS)
    }

  private def send(ws: WebSocket, text: String): Unit =
    ws.sendText(text, true).get(5, TimeUnit.SECONDS)

  @Test
  def theHandlersAnswerTheConnection(): Unit =
    withConnection("/echo/World") { (ws, messages) =>
      assertEquals("Hello World", messages.next())
      send(ws, "hi")
      assertEquals("echo hi", messages.next())
    }

  @Test
  def theFiltersOfTheRouteApplyToTheUpgrade(): Unit =
    val rejected = assertThrows(classOf[ExecutionException], () => withConnection("/private")((_, _) => ()))
    assertEquals(403, assertInstanceOf(classOf[WebSocketHandshakeException], rejected.getCause).getResponse.statusCode())

    withConnection("/private", Some("secret")) { (_, messages) =>
      assertEquals("welcome", messages.next())
    }

  @Test
  def theMessagesAreStreams(): Unit =
    withConnection("/ticks") { (_, ticks) =>
      assertEquals(List("tick 1", "tick 2", "tick 3"), List.fill(3)(ticks.next()))
    }
    withConnection("/upper") { (ws, upper) =>
      send(ws, "hello")
      send(ws, "world")
      assertEquals(List("HELLO", "WORLD"), List.fill(2)(upper.next()))
    }

  @Test
  def theJobsAreHandledConcurrently(): Unit =
    withConnection("/jobs") { (ws, messages) =>
      send(ws, "1")
      send(ws, "2")
      // up to 4 at the same time: in any order
      assertEquals(Set("done 1", "done 2"), Set(messages.next(), messages.next()))
    }

/** The text messages of a connection. */
private class Messages extends WebSocket.Listener:

  private val received = LinkedBlockingQueue[String]()
  private val text = StringBuilder()

  override def onText(webSocket: WebSocket, data: CharSequence, last: Boolean): CompletionStage[?] =
    text.append(data)
    if last then
      received.add(text.toString)
      text.clear()
    webSocket.request(1)
    null

  def next(): String =
    Option(received.poll(5, TimeUnit.SECONDS)).getOrElse(throw AssertionError("no message"))

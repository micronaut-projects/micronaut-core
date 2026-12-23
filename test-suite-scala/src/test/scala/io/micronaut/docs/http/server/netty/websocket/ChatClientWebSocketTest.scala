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
package io.micronaut.docs.http.server.netty.websocket

import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Requires
import io.micronaut.runtime.server.EmbeddedServer
import io.micronaut.web.router.builder.HttpRouteBuilder
import io.micronaut.web.router.builder.HttpRoutes
import io.micronaut.websocket.WebSocketClient
import jakarta.inject.Singleton
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import reactor.core.publisher.Flux
import reactor.core.publisher.Mono

import java.time.Duration
import java.util.concurrent.TimeUnit
import scala.jdk.CollectionConverters.*
import scala.util.Using

class ChatClientWebSocketTest:

  private def awaitReply(client: ChatClientWebSocket, reply: String): Unit =
    val deadline = System.nanoTime() + Duration.ofSeconds(15).toNanos
    while !client.getReplies.contains(reply) && System.nanoTime() < deadline do Thread.sleep(50)
    assertTrue(client.getReplies.contains(reply), client.getReplies.toString)

  @Test
  def theClientSendsAndReceivesMessages(): Unit =
    Using.resource(
      ApplicationContext.run(
        classOf[EmbeddedServer],
        Map[String, Object]("spec.name" -> "ChatClientWebSocketTest").asJava
      )
    ) { server =>
      Using.resource(server.getApplicationContext.createBean(classOf[WebSocketClient], server.getURI)) { webSocketClient =>
        Using.resource(
          Flux.from(webSocketClient.connect(classOf[ChatClientWebSocket], "/chat/stuff/fred"))
            .blockFirst(Duration.ofSeconds(10))
        ) { fred =>
          assertNotNull(fred.getSession)
          assertNotNull(fred.getRequest)
          assertEquals("stuff", fred.getTopic)
          assertEquals("fred", fred.getUsername)

          fred.send("one")
          awaitReply(fred, "[fred] one")

          assertEquals("two", fred.sendAsync("two").get(10, TimeUnit.SECONDS))
          awaitReply(fred, "[fred] two")

          assertEquals("three", Mono.from(fred.sendRx("three")).block(Duration.ofSeconds(10)))
          awaitReply(fred, "[fred] three")
        }
      }
    }

/** Answers each message of the client under test. */
@Requires(property = "spec.name", value = "ChatClientWebSocketTest")
@Singleton
class ChatRoutes extends HttpRoutes:

  override def routes(routes: HttpRouteBuilder): Unit =
    routes.GET("/chat/{topic}/{username}").webSocket(ws => ws
      .onMessage(classOf[String], (session, message) =>
        val username = session.getUriVariables.get("username", classOf[String]).orElseThrow()
        session.sendAsync(s"[$username] $message")))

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
import io.micronaut.http.client.BlockingHttpClient
import io.micronaut.http.client.HttpClient
import io.micronaut.http.server.netty.configuration.NettyHttpServerConfiguration
import io.micronaut.runtime.server.EmbeddedServer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

import scala.util.Using

class MainApplicationTest:

  private val args = Array("-micronaut.server.port=-1", "-spec.name=MainApplicationTest")

  private def withClient(start: Array[String] => ApplicationContext)(test: (ApplicationContext, BlockingHttpClient) => Unit): Unit =
    Using.resource(start(args)) { context =>
      Using.resource(context.createBean(classOf[HttpClient], context.getBean(classOf[EmbeddedServer]).getURL)) { client =>
        test(context, client.toBlocking)
      }
    }

  @Test
  def routesInTheMainMethod(): Unit =
    withClient(MainApplication.start) { (_, http) =>
      assertEquals("Hello World", http.retrieve("/hello/World"))
    }

  @Test
  def routesThatUseBeans(): Unit =
    withClient(MainApplication.startWithBeans) { (_, http) =>
      val saved = http.retrieve(HttpRequest.POST("/items", Item(0, "Pen")), classOf[Item])
      assertEquals("Pen", http.retrieve(HttpRequest.GET[Any](s"/items/${saved.id}"), classOf[Item]).name)
    }

  @Test
  def chosenServerWithItsConfiguration(): Unit =
    withClient(MainApplication.startOnNetty) { (context, http) =>
      assertEquals("pong", http.retrieve("/ping"))
      assertEquals(16384, context.getBean(classOf[NettyHttpServerConfiguration]).getMaxHeaderSize)
    }

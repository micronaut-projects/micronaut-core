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

// tag::imports[]
import io.micronaut.context.ApplicationContext
import io.micronaut.http.HttpResponse
import io.micronaut.http.MediaType
import io.micronaut.http.server.HttpApplication
import io.micronaut.http.server.netty.NettyEmbeddedServer
import io.micronaut.http.server.netty.configuration.NettyHttpServerConfiguration
// end::imports[]

/** Routes declared in the main method. Each example returns the context, so that the test can stop it. */
object MainApplication:

  // tag::main[]
  def main(args: Array[String]): Unit =
    start(args)

  def start(args: Array[String]): ApplicationContext =
    HttpApplication.run(args, routes =>
      routes.GET("/hello/{name}", (request, vars) => // <1>
        HttpResponse.ok(s"Hello ${vars.getString("name")}").contentType(MediaType.TEXT_PLAIN_TYPE)))
  // end::main[]

  // tag::beans[]
  def startWithBeans(args: Array[String]): ApplicationContext =
    HttpApplication.run(args, (routes, beans) => // <1>
      val items = beans.getBean(classOf[ItemRepository]) // <2>
      routes.GET("/items/{id}", (request, vars) => HttpResponse.ok(items.find(vars.getLong("id"))))
      routes.POST("/items").body(classOf[Item]).handle((request, vars, item) => HttpResponse.created(items.save(item))))
  // end::beans[]

  // tag::server[]
  def startOnNetty(args: Array[String]): ApplicationContext =
    HttpApplication.build(args*) // <1>
      .server(classOf[NettyEmbeddedServer]) // <2>
      .configure(classOf[NettyHttpServerConfiguration], netty => netty.setMaxHeaderSize(16384)) // <3>
      .property("micronaut.server.idle-timeout", "5m") // <4>
      .routes(routes => routes.GET("/ping", (request, vars) =>
        HttpResponse.ok("pong").contentType(MediaType.TEXT_PLAIN_TYPE)))
      .start()
  // end::server[]

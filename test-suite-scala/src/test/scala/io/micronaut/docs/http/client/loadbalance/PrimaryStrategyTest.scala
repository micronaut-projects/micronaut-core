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
package io.micronaut.docs.http.client.loadbalance

import io.micronaut.context.ApplicationContext
import io.micronaut.http.client.LoadBalancerResolver
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import reactor.core.publisher.Mono

import java.util.List as JList
import java.util.Map as JMap
import scala.util.Using

class PrimaryStrategyTest:

  @Test
  def theNamedStrategyBeanPicksTheInstance(): Unit =
    val properties = JMap.of[String, Object](
      "spec.name", "PrimaryStrategyTest",
      "micronaut.http.services.foo.urls", JList.of("http://foo1", "http://foo2"),
      "micronaut.http.services.foo.load-balancer-strategy", "primary"
    )
    Using.resource(ApplicationContext.run(properties)) { context =>
      val loadBalancer = context.getBean(classOf[LoadBalancerResolver]).resolve("foo").orElseThrow()
      for _ <- 1 to 3 do
        assertEquals("foo1", Mono.from(loadBalancer.select()).block().getURI.getHost)
    }

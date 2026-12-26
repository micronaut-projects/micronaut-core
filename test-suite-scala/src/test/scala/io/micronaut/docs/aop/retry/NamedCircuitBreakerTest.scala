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
package io.micronaut.docs.aop.retry

import io.micronaut.context.ApplicationContext
import io.micronaut.retry.CircuitBreakerRegistry
import io.micronaut.retry.CircuitState
import io.micronaut.retry.exception.CircuitOpenException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

import java.util.NoSuchElementException
import scala.jdk.CollectionConverters.*
import scala.util.Using

class NamedCircuitBreakerTest:

  // the configuration of the guide
  private val configuration = Map[String, Object](
    "micronaut.retry.circuit-breakers.inventory.reset" -> "30s",
    "micronaut.retry.circuit-breakers.inventory.attempts" -> "1",
    "micronaut.retry.circuit-breakers.shipping.reset" -> "30s",
    "micronaut.retry.circuit-breakers.shipping.request-volume-threshold" -> "4",
    "micronaut.retry.circuit-breakers.shipping.failure-ratio" -> "0.5",
    "micronaut.retry.circuit-breakers.shipping.success-threshold" -> "2",
    "micronaut.retry.circuit-breakers.shipping.skip-on" -> List("java.util.NoSuchElementException").asJava
  ).asJava

  @Test
  def testMethodsOfOneNameShareTheCircuit(): Unit =
    Using.resource(ApplicationContext.run(configuration)) { context =>
      val service = context.getBean(classOf[InventoryService])
      val client = context.getBean(classOf[InventoryClient])
      val warehouse = context.getBean(classOf[Warehouse])
      val registry = context.getBean(classOf[CircuitBreakerRegistry])

      // the attempt and its two retries fail and open the circuit
      assertThrows(classOf[IllegalStateException], () => service.stock("apple"))
      assertEquals(3, warehouse.calls)
      assertEquals(CircuitState.OPEN, registry.findState("inventory").orElseThrow())

      // the other method and the registry fail fast, without calling the warehouse
      warehouse.available = true
      val e = assertThrows(classOf[IllegalStateException], () => service.reserve("apple"))
      assertEquals("Warehouse unavailable", e.getMessage)
      assertThrows(classOf[IllegalStateException], () => client.stock("apple"))
      assertEquals(3, warehouse.calls)
    }

  @Test
  def testGuardReportsOutcomesToARollingWindow(): Unit =
    Using.resource(ApplicationContext.run(configuration)) { context =>
      val client = context.getBean(classOf[InventoryClient])
      val warehouse = context.getBean(classOf[Warehouse])
      val registry = context.getBean(classOf[CircuitBreakerRegistry])

      // two failures: the window of four calls is not full
      assertThrows(classOf[IllegalStateException], () => client.ship("order-1"))
      assertThrows(classOf[IllegalStateException], () => client.ship("order-1"))
      assertEquals(CircuitState.CLOSED, registry.findState("shipping").orElseThrow())

      // a skipOn exception counts as a success
      warehouse.available = true
      assertThrows(classOf[NoSuchElementException], () => client.ship("unknown"))
      val snapshot = registry.findSnapshot("shipping").orElseThrow()
      assertEquals(3, snapshot.calls())
      assertEquals(2, snapshot.failures())
      assertEquals(CircuitState.CLOSED, snapshot.state())

      // the fourth call fills the window: two failures of four reach the ratio 0.5
      assertEquals("tracking-order-1", client.ship("order-1"))
      assertEquals(CircuitState.OPEN, registry.findState("shipping").orElseThrow())

      // the guard fails fast
      assertThrows(classOf[CircuitOpenException], () => client.ship("order-1"))
      assertEquals(4, warehouse.calls)
    }

  @Test
  def testRollingWindowOnTheAnnotation(): Unit =
    Using.resource(ApplicationContext.run(configuration)) { context =>
      val service = context.getBean(classOf[PricingService])
      val warehouse = context.getBean(classOf[Warehouse])
      val registry = context.getBean(classOf[CircuitBreakerRegistry])

      // two calls that fail after their retry: the window of four calls is not full
      assertThrows(classOf[IllegalStateException], () => service.price("apple"))
      assertThrows(classOf[IllegalStateException], () => service.price("apple"))
      assertEquals(4, warehouse.calls)
      val window = registry.findSnapshot("pricing").orElseThrow()
      assertEquals(CircuitState.CLOSED, window.state())
      assertEquals(2, window.calls())
      assertEquals(2, window.failures())

      // a skipOn exception counts as a success
      warehouse.available = true
      assertThrows(classOf[NoSuchElementException], () => service.price("unknown"))
      assertEquals(CircuitState.CLOSED, registry.findState("pricing").orElseThrow())

      // the fourth call fills the window: two failures of four reach the ratio 0.5
      assertEquals(BigDecimal(10), service.price("apple"))
      val snapshot = registry.findSnapshot("pricing").orElseThrow()
      assertEquals(CircuitState.OPEN, snapshot.state())
      assertEquals(4, snapshot.requestVolumeThreshold())
      assertEquals(1, snapshot.openedCount())

      // the open circuit fails fast
      val calls = warehouse.calls
      assertThrows(classOf[IllegalStateException], () => service.price("apple"))
      assertEquals(calls, warehouse.calls)
    }

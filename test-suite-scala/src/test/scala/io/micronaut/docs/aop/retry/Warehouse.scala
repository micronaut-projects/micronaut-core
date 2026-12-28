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

import jakarta.inject.Singleton

import java.util.NoSuchElementException
import java.util.concurrent.atomic.AtomicInteger

/** A remote warehouse of the circuit breaker examples: it fails while it is unavailable. */
@Singleton
class Warehouse:

  private val callCount = AtomicInteger()
  @volatile var available = false

  def calls: Int = callCount.get()

  def stock(sku: String): Int =
    call(sku)
    10

  def reserve(sku: String): Unit = call(sku)

  def ship(order: String): String =
    call(order)
    s"tracking-$order"

  def price(sku: String): BigDecimal =
    call(sku)
    BigDecimal(10)

  private def call(id: String): Unit =
    callCount.incrementAndGet()
    if !available then
      throw IllegalStateException("Warehouse unavailable")
    if id == "unknown" then
      throw NoSuchElementException(s"Unknown: $id")

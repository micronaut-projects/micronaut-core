/*
 * Copyright 2017-2026 original authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * You may not use this file except in compliance with the License.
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
package io.micronaut.docs.ioc.beans

import io.micronaut.core.beans.BeanIntrospection
import io.micronaut.core.beans.BeanWrapper
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Disabled
import org.junit.jupiter.api.Test

import java.time.Clock
import scala.jdk.CollectionConverters.*

class IntrospectionSpec:

  @Test
  def testRetrieveInspection(): Unit =

    // tag::usage[]
    val introspection = BeanIntrospection.getIntrospection(classOf[Person]) // <1>
    val person = introspection.instantiate("John") // <2>
    println("Hello " + person.name)

    val property = introspection.getRequiredProperty("name", classOf[String]) // <3>
    property.set(person, "Fred") // <4>
    val name = property.get(person) // <5>
    println("Hello " + person.name)
    // end::usage[]

    assertEquals("Fred", name)

  @Test
  def testBeanWrapper(): Unit =
    // tag::wrapper[]
    val wrapper = BeanWrapper.getWrapper(Person("Fred")) // <1>

    wrapper.setProperty("age", "20") // <2>
    val newAge = wrapper.getRequiredProperty("age", classOf[Int]) // <3>

    println("Person's age now " + newAge)
    // end::wrapper[]
    assertEquals(20, newAge)

  @Test
  def testVehicle(): Unit =
    val introspection = BeanIntrospection.getIntrospection(classOf[Vehicle])
    val vehicle = introspection.instantiate("Subaru", "WRX", 2)
    assertEquals("Subaru", vehicle.make)
    assertEquals("WRX", vehicle.model)
    assertEquals(2, vehicle.axles)

  @Test
  def testBusiness(): Unit =
    val introspection = BeanIntrospection.getIntrospection(classOf[Business])
    val business = introspection.instantiate("Apple")
    assertEquals("Apple", business.name)

  @Test
  def testUser(): Unit =
    val introspection = BeanIntrospection.getIntrospection(classOf[User])
    val user = introspection.instantiate("Apple")
    assertEquals("Apple", user.name)
    assertEquals(18, user.age)
    assertEquals(2, introspection.getBeanProperties.size)
    introspection.getRequiredProperty("age", classOf[Int]).set(user, 23)
    assertEquals(23, user.age)

  @Disabled("Needs a Micronaut Scala release built on Micronaut Core 5.3 (micronaut-scala#61)")
  @Test
  def testGreeter(): Unit =
    val introspection = BeanIntrospection.getIntrospection(classOf[Greeter])
    val greeter = introspection.instantiate()
    val clock = Clock.systemUTC()
    introspection.getRequiredProperty("clock", classOf[Clock]).set(greeter, clock)
    assertEquals(1, introspection.getBeanProperties.size)
    assertEquals(clock, greeter.getClock)

  @Test
  def testShipmentConstructors(): Unit =
    // tag::constructors[]
    val introspection = BeanIntrospection.getIntrospection(classOf[Shipment])

    val constructors = introspection.getConstructors.asScala // <1>

    val byItem = constructors
      .find(_.getArguments.length == 1)
      .get // <2>

    val shipment = byItem.instantiate("book") // <3>
    // end::constructors[]

    assertEquals(2, constructors.size)
    assertEquals(introspection.getConstructor.getArguments.length, constructors.head.getArguments.length)
    assertEquals("book", shipment.item)
    assertEquals(1, shipment.quantity)

  @Test
  def testDeliveryExecutableConstructor(): Unit =
    val constructors = BeanIntrospection.getIntrospection(classOf[Delivery]).getConstructors.asScala

    assertEquals(2, constructors.size)
    val delivery = constructors.find(_.getArguments.length == 1).get.instantiate("Main Street")
    assertEquals("Main Street", delivery.address)

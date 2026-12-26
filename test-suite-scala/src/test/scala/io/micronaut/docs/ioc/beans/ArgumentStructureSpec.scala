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
package io.micronaut.docs.ioc.beans

import io.micronaut.core.`type`.Argument
import io.micronaut.core.`type`.GenericPlaceholder
import io.micronaut.core.`type`.WildcardArgument
import io.micronaut.core.beans.BeanIntrospection
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ArgumentStructureSpec:

  @Test
  def testArgumentStructure(): Unit =
    // tag::structure[]
    val introspection = BeanIntrospection.getIntrospection(classOf[Catalog[?]])
    val prices = introspection.getRequiredProperty("prices", classOf[List[?]]).asArgument // List[? <: Number]
    val items = introspection.getRequiredProperty("items", classOf[List[?]]).asArgument // List[T]
    val samples = introspection.getRequiredProperty("samples", classOf[Array[Object]]).asArgument // Array[T]

    val wildcard = prices.getTypeParameters.head
    assertTrue(wildcard.isWildcard) // <1>
    assertEquals(classOf[Number], wildcard.asInstanceOf[WildcardArgument[?]].getUpperBounds.getFirst.getType)

    val variable = items.getTypeParameters.head
    assertTrue(variable.isUnresolvedTypeVariable) // <2>
    assertEquals("T", variable.asInstanceOf[GenericPlaceholder[?]].getVariableName)

    assertTrue(samples.componentType().equalsStructure(variable)) // <3>
    assertTrue(variable.arrayType().equalsStructure(samples))

    val listOfNumber = Argument.of(classOf[List[?]], classOf[Number])
    assertTrue(prices.equalsType(listOfNumber)) // <4>
    assertFalse(prices.equalsStructure(listOfNumber))
    // end::structure[]

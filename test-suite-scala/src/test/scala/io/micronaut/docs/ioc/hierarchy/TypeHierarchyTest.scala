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
package io.micronaut.docs.ioc.hierarchy

import io.micronaut.core.`type`.Argument
import io.micronaut.core.`type`.TypeHierarchies
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

import java.util.AbstractList
import java.util.ArrayList
import java.util.function.Supplier
import scala.jdk.CollectionConverters.*

class TypeHierarchyTest:

  @Test
  def readsTheRecordedHierarchy(): Unit =
    // tag::usage[]
    val hierarchy = TypeHierarchies.find(classOf[Payload[?]]).orElseThrow() // <1>

    val variables = hierarchy.getTypeVariables // <2>
    val superclass = hierarchy.getGenericSuperclass.orElseThrow() // <3>
    val closure = hierarchy.getTypeClosure(Argument.of(classOf[Payload[?]], classOf[Integer])) // <4>
    // end::usage[]

    val types = closure.asScala.toList.map(_.getType)
    assertEquals("T", variables.getFirst.getName)
    assertEquals(classOf[Number], variables.getFirst.getType)
    assertEquals(classOf[ArrayList[?]], superclass.getType)
    assertTrue(superclass.getTypeParameters.head.isTypeVariable)
    assertEquals(List(classOf[Payload[?]], classOf[ArrayList[?]], classOf[AbstractList[?]]), types.take(3))
    assertEquals(classOf[Integer], closure.get(1).getTypeParameters.head.getType)
    assertEquals(List(classOf[Supplier[?]], classOf[Object]), types.takeRight(2))

    val arrayList = TypeHierarchies.find(classOf[ArrayList[?]]).orElseThrow()
    assertEquals("E", arrayList.getTypeVariables.getFirst.getName)

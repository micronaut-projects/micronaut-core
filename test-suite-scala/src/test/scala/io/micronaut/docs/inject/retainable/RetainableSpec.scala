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
package io.micronaut.docs.inject.retainable

import io.micronaut.context.ApplicationContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Disabled
import org.junit.jupiter.api.Test

import java.util.Map as JMap
import scala.jdk.CollectionConverters.*
import scala.util.Using

class RetainableSpec:

  @Disabled("Micronaut Scala 1.0.0-M3 records the defaults of omitted annotation members (micronaut-scala#61)")
  @Test
  def testEachComposedAnnotationReportsTheOccurrenceItIntroduced(): Unit =
    Using.resource(ApplicationContext.run()) { context =>
      val definition = context.getBeanDefinition(classOf[CodeValidator])

      // tag::read[]
      val min = definition.getAnnotation(classOf[MinLength].getName).getStereotypes.getFirst
      val max = definition.getAnnotation(classOf[MaxLength].getName).getStereotypes.getFirst

      assertEquals(classOf[Limit].getName, min.getAnnotationName)
      assertEquals(JMap.of("min", 3), min.getValues) // @Limit(min = 3)
      assertEquals(JMap.of("max", 9), max.getValues) // @Limit(max = 9)
      // end::read[]
    }

  @Test
  def testTheFlatIndexCannotAttributeTheOccurrences(): Unit =
    Using.resource(ApplicationContext.run()) { context =>
      val definition = context.getBeanDefinition(classOf[CodeValidator])

      assertEquals(
        Set(classOf[MinLength].getName, classOf[MaxLength].getName),
        definition.getAnnotationNamesByStereotype(classOf[Limit]).asScala.toSet
      )
    }

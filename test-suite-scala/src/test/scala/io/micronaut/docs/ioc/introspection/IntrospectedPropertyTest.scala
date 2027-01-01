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
package io.micronaut.docs.ioc.introspection

import io.micronaut.core.annotation.Introspected
import io.micronaut.core.beans.BeanIntrospection
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class IntrospectedPropertyTest:

  @Test
  def testIntrospectedPropertyMetadata(): Unit =
    // tag::metadata[]
    val introspection = BeanIntrospection.getIntrospection(classOf[Book])
    val property = introspection.getRequiredProperty("title", classOf[String])
    val externalName = property.stringValue(classOf[Introspected.Property], "name")
    // end::metadata[]

    assertEquals("book_title", externalName.orElseThrow())
    assertTrue(property.isReadWrite)
    assertTrue(introspection.getRequiredProperty("author", classOf[String]).isReadOnly)

  @Test
  def testJacksonPropertyMetadata(): Unit =
    val introspection = BeanIntrospection.getIntrospection(classOf[User])
    val property = introspection.getRequiredProperty("displayName", classOf[String])

    assertEquals("display_name", property.stringValue(classOf[Introspected.Property], "name").orElseThrow())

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
package io.micronaut.docs.replaces.named

import io.micronaut.context.ApplicationContext
import io.micronaut.inject.qualifiers.Qualifiers
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ReplacesNamedTest:

  @Test
  def testReplacingOneFactoryKeepsTheNamedBean(): Unit =
    val context = ApplicationContext.run()
    try
      assertEquals(50, context.getBean(classOf[RateLimit]).permits)
      assertEquals(100, context.getBean(classOf[RateLimit], Qualifiers.byName("search")).permits)
      assertEquals(2, context.getBeansOfType(classOf[RateLimit]).size())
    finally context.close()

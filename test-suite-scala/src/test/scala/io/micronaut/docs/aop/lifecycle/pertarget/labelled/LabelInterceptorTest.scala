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
package io.micronaut.docs.aop.lifecycle.pertarget.labelled

import io.micronaut.context.ApplicationContext
import io.micronaut.inject.qualifiers.Qualifiers
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Disabled
import org.junit.jupiter.api.Test

import java.util.Map as JMap
import scala.util.Using

class LabelInterceptorTest:

  @Disabled("Needs a Micronaut Scala release built on Micronaut Core 5.3 (micronaut-scala#61)")
  @Test
  def testEachTargetIsLabelledWithItsQualifier(): Unit =
    val properties = JMap.of[String, Object]("labelled-channels.sms.sender", "Fred", "labelled-channels.email.sender", "Bob")
    Using.resource(ApplicationContext.run(properties)) { context =>
      // tag::test[]
      val sms = context.getBean(classOf[Channel], Qualifiers.byName("sms"))
      val email = context.getBean(classOf[Channel], Qualifiers.byName("email"))

      assertEquals("[sms] Hello from Fred", sms.send("Hello"))
      assertEquals("[email] Hello from Bob", email.send("Hello"))
      // end::test[]
    }

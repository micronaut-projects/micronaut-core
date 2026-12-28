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
package io.micronaut.docs.inject.tracer

import io.micronaut.context.ApplicationContext
import io.micronaut.context.BeanResolutionTracerProvider.Activation
import io.micronaut.context.env.Environment
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

import java.util.Map as JMap
import java.util.Set as JSet
import scala.util.Using

class TimingTracerSpec:

  @Test
  def testRegisterTracer(): Unit =
    // tag::register[]
    val tracer = TimingTracer()
    val builder = ApplicationContext.builder()
      .properties(JMap.of("spec.name", "TimingTracerSpec"))
      .beanResolutionTracer(tracer) // <1>
    Using.resource(builder.start()) { context =>
      context.getBean(classOf[Greeter])
    }
    // end::register[]

    assertTrue(tracer.timings.contains(classOf[Greeter].getName))

  @Test
  def testProviderEnabledInDevelopment(): Unit =
    val provider = TimingTracerProvider()

    assertTrue(provider.isEnabled(activation(Environment.DEVELOPMENT)))
    assertFalse(provider.isEnabled(activation("prod")))

  private def activation(environmentName: String): Activation =
    new Activation:
      override def getEnvironmentNames: JSet[String] = JSet.of(environmentName)
      override def isDiscoveryEnabled: Boolean = false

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

// tag::imports[]
import io.micronaut.context.BeanResolutionTracer
import io.micronaut.context.BeanResolutionTracer.Injection
import io.micronaut.context.BeanResolutionTracer.Resolution
import io.micronaut.core.`type`.Argument
import io.micronaut.inject.BeanDefinition

import scala.collection.concurrent.TrieMap
import scala.collection.mutable
// end::imports[]

// tag::class[]
class TimingTracer extends BeanResolutionTracer:

  private val starts = ThreadLocal.withInitial(() => mutable.Stack.empty[Long]) // <1>
  private val recorded = TrieMap.empty[String, Long]

  override def traceBeanCreation(resolution: Resolution, definition: BeanDefinition[?], beanType: Argument[?]): Unit =
    starts.get().push(System.nanoTime()) // <2>

  override def traceBeanCreated(resolution: Resolution, definition: BeanDefinition[?]): Unit =
    val took = System.nanoTime() - starts.get().pop() // <3>
    recorded.put(definition.getBeanType.getName, took)

  override def traceBeanCreationFailed(resolution: Resolution, definition: BeanDefinition[?], failure: Throwable): Unit =
    starts.get().pop() // <4>

  override def traceInjectBean(resolution: Resolution, injection: Injection): Unit =
    () // injection points are not timed

  def timings: Map[String, Long] = recorded.toMap
// end::class[]

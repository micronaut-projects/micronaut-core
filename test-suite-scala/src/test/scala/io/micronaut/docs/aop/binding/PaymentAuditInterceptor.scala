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
package io.micronaut.docs.aop.binding

// tag::imports[]
import io.micronaut.aop.MethodInterceptor
import io.micronaut.aop.MethodInvocationContext
import jakarta.inject.Singleton

import java.util.concurrent.ConcurrentLinkedQueue
import scala.jdk.CollectionConverters.*
// end::imports[]

// tag::interceptor[]
@Singleton
@Audit("security") // <1>
@Audit("billing")
class PaymentAuditInterceptor extends MethodInterceptor[Object, Object]:

  private val calls = ConcurrentLinkedQueue[String]()

  override def intercept(context: MethodInvocationContext[Object, Object]): Object =
    calls.add(context.getMethodName)
    context.proceed()

  def audited: List[String] = calls.asScala.toList
// end::interceptor[]

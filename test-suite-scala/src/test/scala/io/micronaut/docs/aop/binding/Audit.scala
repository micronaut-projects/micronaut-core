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
import io.micronaut.aop.Around
import io.micronaut.aop.InterceptorBinding
import io.micronaut.context.annotation.NonBinding

import java.lang.annotation.Documented
import java.lang.annotation.ElementType
import java.lang.annotation.Repeatable
import java.lang.annotation.Retention
import java.lang.annotation.RetentionPolicy
import java.lang.annotation.Target
import scala.annotation.StaticAnnotation
// end::imports[]

// tag::annotation[]
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target(Array(ElementType.TYPE, ElementType.METHOD))
@Repeatable(classOf[Audits]) // <1>
@Around
@InterceptorBinding(bindMembers = true, matchAllOccurrences = true) // <2>
class Audit(
    val value: String, // <3>
    @NonBinding val reason: String = "" // <4>
) extends StaticAnnotation, java.lang.annotation.Annotation:
  override def annotationType(): Class[? <: java.lang.annotation.Annotation] = classOf[Audit]
// end::annotation[]

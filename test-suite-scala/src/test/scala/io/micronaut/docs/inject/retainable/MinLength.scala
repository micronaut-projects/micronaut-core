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

// tag::imports[]
import io.micronaut.context.annotation.AliasFor

import java.lang.annotation.Retention
import java.lang.annotation.RetentionPolicy
import scala.annotation.StaticAnnotation
// end::imports[]

// tag::class[]
@Limit(min = 5) // <1>
@Retention(RetentionPolicy.RUNTIME)
class MinLength(
    @AliasFor(annotation = classOf[Limit], member = "min", applyDefault = true) // <2>
    val value: Int = 5
) extends StaticAnnotation
// end::class[]

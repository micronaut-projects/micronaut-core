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
package io.micronaut.docs.devmode.watch

import io.micronaut.context.annotation.Requires
// tag::imports[]
import io.micronaut.context.WatchableBeanContext
import jakarta.inject.Singleton
// end::imports[]

@Requires(property = "spec.name", value = "BeanWatchSnippetsTest")
// tag::class[]
@Singleton
class SerializerLookup(serializers: List[Serializer], context: WatchableBeanContext):

  context.classChanges().watch { change =>
    if serializers.exists(change.isStaleInstance) then
      context.recreate(this) // <1>
  }

  def serializerFor(value: Any): Serializer =
    serializers.find(_.supports(value)).get
// end::class[]

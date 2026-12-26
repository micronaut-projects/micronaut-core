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
import io.micronaut.context.annotation.EachBean
import io.micronaut.context.annotation.Factory
import io.micronaut.context.watch.ReloadingConfigurationWatcher.Outcome
// end::imports[]

@Requires(property = "spec.name", value = "BeanWatchSnippetsTest")
// tag::class[]
@Factory
class ConnectionPoolFactory:

  @EachBean(classOf[PoolConfiguration])
  def connectionPool(configuration: PoolConfiguration, context: WatchableBeanContext): ConnectionPool =
    val pool = ConnectionPool(configuration)
    val prefix = s"pools.${configuration.name}"
    context.configuration(prefix).watchReloading { change => // <1>
      if change.touches(s"$prefix.url") then
        Outcome.RECREATE // <2>
      else if change.touchesAny(s"$prefix.username", s"$prefix.password") then
        pool.setCredentials(configuration.username, configuration.password)
        pool.softEvictConnections()
        Outcome.APPLIED // <3>
      else
        Outcome.IGNORED // <4>
    }
    pool
// end::class[]

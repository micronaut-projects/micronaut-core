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
package io.micronaut.docs.http.client.loadbalance

import io.micronaut.context.annotation.Requires
// tag::imports[]
import io.micronaut.context.annotation.Prototype
import io.micronaut.discovery.ServiceInstance
import io.micronaut.http.client.loadbalance.LoadBalancerStrategy
import jakarta.inject.Named

import java.util.List as JList
// end::imports[]

@Requires(property = "spec.name", value = "PrimaryStrategyTest")
// tag::class[]
@Prototype // <1>
@Named("primary") // <2>
class PrimaryStrategy extends LoadBalancerStrategy:

  override def select(available: JList[ServiceInstance], discriminator: Object): ServiceInstance =
    available.getFirst // <3>
// end::class[]

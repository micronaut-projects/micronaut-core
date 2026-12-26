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
package io.micronaut.docs.devmode.tck

import io.micronaut.dev.tck.ReloadHarness
import io.micronaut.dev.tck.ReloadTck
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

import java.nio.file.Path
import scala.util.Using

class GreetingRegistryReloadTest:

  @Test
  def theRegistryFollowsAReload(@TempDir tempDir: Path): Unit =
    // tag::harness[]
    Using.resource(ReloadHarness.inDirectory(tempDir)) { harness =>
      harness.property("spec.name", "GreetingRegistryReloadTest")
      harness.property("micronaut.server.port", "-1")
      harness.source("example.Greeter", greeter("one"))
      harness.start()
      harness.source("example.Greeter", greeter("two"))
      harness.reload()
      ReloadTck.assertFollowsReload(harness, context => context.getBean(classOf[GreetingRegistry]).current.orNull)
      ReloadTck.assertRetiredGenerationsCollected(harness)
    }
    // end::harness[]

  @Test
  def theRegistryHandsOutTheNewGreeting(@TempDir tempDir: Path): Unit =
    Using.resource(ReloadHarness.inDirectory(tempDir)) { harness =>
      harness.property("spec.name", "GreetingRegistryReloadTest")
      harness.property("micronaut.server.port", "-1")
      harness.source("example.Greeter", greeter("one"))
      assertEquals(Some("one"), harness.start().getBean(classOf[GreetingRegistry]).current.map(_.greet()))
      harness.source("example.Greeter", greeter("two"))
      assertEquals(Some("two"), harness.reload().getBean(classOf[GreetingRegistry]).current.map(_.greet()))
    }

  // tag::source[]
  private def greeter(answer: String): String =
    s"""
       |package example;
       |
       |@jakarta.inject.Singleton
       |public class Greeter implements io.micronaut.docs.devmode.tck.Greeting {
       |    @Override
       |    public String greet() {
       |        return "$answer";
       |    }
       |}
       |""".stripMargin
  // end::source[]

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

import io.micronaut.context.ApplicationContext
import io.micronaut.context.DefaultBeanContext
import io.micronaut.context.RuntimeBeanDefinition
import io.micronaut.context.env.DevelopmentMode
import io.micronaut.context.reload.ClassChange
import io.micronaut.context.reload.ClassChangeEvent
import io.micronaut.context.reload.ReloadStrategy
import io.micronaut.context.watch.ConfigurationChange
import io.micronaut.context.watch.ReloadingConfigurationWatcher.Outcome
import io.micronaut.inject.qualifiers.Qualifiers
import io.micronaut.web.router.RouteBuilder
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test

import java.util.List as JList
import java.util.Set as JSet
import scala.jdk.CollectionConverters.*
import scala.util.Using

class BeanWatchSnippetsTest:

  private val properties = Map[String, Object](
    "spec.name" -> "BeanWatchSnippetsTest",
    "pools.default.url" -> "jdbc:h2:mem:one",
    "pools.default.username" -> "sa",
    "pools.default.password" -> "one",
    DevelopmentMode.PROPERTY -> java.lang.Boolean.TRUE
  ).asJava

  private def withContext(test: ApplicationContext => Unit): Unit =
    Using.resource(ApplicationContext.builder(properties).start())(test)

  private def retiringThisLoader(): ClassChangeEvent =
    // every class of the test's loader is a class of the retired generation
    val loader = classOf[BeanWatchSnippetsTest].getClassLoader
    ClassChangeEvent(
      classOf[BeanWatchSnippetsTest],
      JSet.of(loader),
      loader,
      JList.of(ClassChange(classOf[StringSerializer].getName, ClassChange.Kind.MODIFIED)),
      ReloadStrategy.RESTART
    )

  @Test
  def theRouteTableFollowsTheRouteBuildersRegistered(): Unit =
    withContext { context =>
      val table = context.getBean(classOf[RouteTable])
      val before = table.builders.size

      context.registerBeanDefinition(
        RuntimeBeanDefinition.builder(
          classOf[RouteBuilder],
          () => throw UnsupportedOperationException("never created: the watch reads definitions only")
        ).singleton(true).build()
      )

      assertEquals(before + 1, table.builders.size)
    }

  @Test
  def theCodecHandlersSeeEachAddition(): Unit =
    withContext { context =>
      val registry = context.getBean(classOf[CodecRegistry])
      assertEquals(Set(classOf[JsonCodec]), registry.codecs.map(_.getBeanType))

      val text = new Codec:
        override def mediaType: String = "text/plain"
      context.registerBeanDefinition(
        RuntimeBeanDefinition.builder(classOf[Codec], () => text).named("text").singleton(true).build()
      )

      assertEquals(2, registry.codecs.size)
    }

  @Test
  def thePoolAppliesNewCredentialsAndIsRecreatedForANewUrl(): Unit =
    withContext { context =>
      val beanContext = context.asInstanceOf[DefaultBeanContext]
      def change(key: String): JList[Outcome] =
        beanContext.notifyConfigurationChange(ConfigurationChange.ofKeys(JSet.of(key)))
      def currentPool: ConnectionPool = context.getBean(classOf[ConnectionPool], Qualifiers.byName("default"))
      val pool = currentPool

      assertEquals(JList.of(Outcome.APPLIED), change("pools.default.password"))
      assertEquals(1, pool.evictions)
      assertSame(pool, currentPool)

      assertEquals(JList.of(Outcome.IGNORED), change("pools.default.maximum-pool-size"))

      assertEquals(JList.of(Outcome.RECREATE), change("pools.default.url"))
      assertNotSame(pool, currentPool)
    }

  @Test
  def theSerializerRegistryBuildsItsStateFromTheFirstBatch(): Unit =
    withContext { context =>
      val registry = context.getBean(classOf[SerializerRegistry])
      assertEquals(List(classOf[StringSerializer]), registry.serializers.map(_.getBeanType))
    }

  @Test
  def theCacheForgetsTheClassesAReloadRetires(): Unit =
    withContext { context =>
      val cache = context.getBean(classOf[TypeDescriptionCache])
      cache.describe(classOf[StringSerializer])
      cache.describe(classOf[String])

      context.publishEvent(retiringThisLoader())

      // String comes from the JDK, not from the retired generation
      assertEquals(1, cache.size)
    }

  @Test
  def theLookupAndItsDependentsAreRecreatedWhenASerializerClassIsRetired(): Unit =
    withContext { context =>
      val writer = context.getBean(classOf[Writer])
      val lookup = writer.lookup
      assertEquals("\"a\"", writer.write("a"))

      context.publishEvent(retiringThisLoader())

      val recreated = context.getBean(classOf[Writer])
      assertNotSame(writer, recreated)
      assertNotSame(lookup, recreated.lookup)
      assertSame(recreated.lookup, context.getBean(classOf[SerializerLookup]))
      assertFalse(recreated.write("b").isEmpty)
    }

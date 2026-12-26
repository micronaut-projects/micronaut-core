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
package io.micronaut.inject.context.retain.observed

import io.micronaut.context.ApplicationContext
import io.micronaut.context.BeanRegistration
import io.micronaut.context.DefaultBeanContext
import io.micronaut.context.reload.AnnotatedBeanRetentionPolicy
import io.micronaut.context.reload.PolicyRetentionCriteria
import io.micronaut.context.watch.ConfigurationChange
import io.micronaut.inject.qualifiers.Qualifiers
import spock.lang.Specification
import spock.lang.Unroll

/**
 * A retained bean is released by a change under the prefix of any configuration bean in its closure, which its
 * retention does not have to name: the configuration of the factory that produced it, an {@code @EachProperty} entry
 * under its own prefix, and nested configuration.
 */
class ObservedConfigurationSpec extends Specification {

    private static final Map<String, Object> PROPERTIES = [
        'spec.name'                 : 'ObservedConfigurationSpec',
        'observed.client.timeout'   : '5',
        'observed.client.pool.size' : '3',
        'observed.servers.a.port'   : '1',
        'observed.servers.b.port'   : '2',
        'observed.unrelated.value'  : 'x'
    ]

    void "with no change every retained bean is kept, without the configuration beans it was made from"() {
        given:
        ApplicationContext first = start(List.of(), PROPERTIES)
        Map<String, Object> beans = beansOf(first)
        Object settings = first.getBean(ClientSettings)

        when:
        Collection<BeanRegistration<?>> retained = stopRetaining(first, [])
        ApplicationContext second = start(retained, PROPERTIES)

        then: "the next context serves the same beans, made from configuration beans of its own"
        beansOf(second).every { name, bean -> bean.is(beans[name]) }
        !retained*.bean.any { it instanceof ClientSettings || it instanceof ClientSettings.PoolSettings || it instanceof ServerSettings }
        !second.getBean(ClientSettings).is(settings)

        cleanup:
        second?.close()
    }

    void "a change under the configuration of the factory releases its products, whatever prefixes they name"() {
        given:
        ApplicationContext first = start(List.of(), PROPERTIES)
        Map<String, Object> beans = beansOf(first)

        when:
        Collection<BeanRegistration<?>> retained = stopRetaining(first, ['observed.client.timeout'])
        ApplicationContext second = start(retained, PROPERTIES + ['observed.client.timeout': '9'])
        Map<String, Object> next = beansOf(second)

        then: "the products made from the changed configuration are made again from it"
        !next.unnamed.is(beans.unnamed)
        next.unnamed.value == 9
        !next.other.is(beans.other)
        next.other.value == 9

        and: "the bean of the nested pool configuration, which the change did not touch, is kept"
        next.pool.is(beans.pool)

        and: "the connections, made from other configuration, are kept"
        next.a.is(beans.a)
        next.b.is(beans.b)

        cleanup:
        second?.close()
    }

    void "a change under nested configuration releases the bean that received it"() {
        given:
        ApplicationContext first = start(List.of(), PROPERTIES)
        Map<String, Object> beans = beansOf(first)

        when:
        Collection<BeanRegistration<?>> retained = stopRetaining(first, ['observed.client.pool.size'])
        ApplicationContext second = start(retained, PROPERTIES + ['observed.client.pool.size': '8'])
        Map<String, Object> next = beansOf(second)

        then: "the change is also under the factory's prefix, which holds the nested one"
        !next.pool.is(beans.pool)
        next.pool.size == 8
        !next.unnamed.is(beans.unnamed)
        next.a.is(beans.a)

        cleanup:
        second?.close()
    }

    void "a prefix the retention names still releases the bean that names it, and only it"() {
        given:
        ApplicationContext first = start(List.of(), PROPERTIES)
        Map<String, Object> beans = beansOf(first)

        when:
        Collection<BeanRegistration<?>> retained = stopRetaining(first, ['observed.unrelated.value'])

        then:
        !retained*.bean.any { it.is(beans.other) }
        retained*.bean.any { it.is(beans.unnamed) }
        retained*.bean.any { it.is(beans.pool) }

        cleanup:
        start(retained, PROPERTIES).close()
    }

    void "a change under an @EachProperty entry releases only the beans made from that entry"() {
        given:
        ApplicationContext first = start(List.of(), PROPERTIES)
        Map<String, Object> beans = beansOf(first)

        when:
        Collection<BeanRegistration<?>> retained = stopRetaining(first, ['observed.servers.a.port'])
        ApplicationContext second = start(retained, PROPERTIES + ['observed.servers.a.port': '7'])
        Map<String, Object> next = beansOf(second)

        then:
        !next.a.is(beans.a)
        next.a.port == 7
        next.b.is(beans.b)
        next.unnamed.is(beans.unnamed)
        next.pool.is(beans.pool)

        cleanup:
        second?.close()
    }

    @Unroll
    void "after #kept restart(s) that kept them, a change of #changed releases #released"() {
        given: "contexts that adopt the beans, and never make the configuration beans they were made from"
        ApplicationContext context = start(List.of(), PROPERTIES)
        Map<String, Object> beans = beansOf(context)
        kept.times {
            context = start(stopRetaining(context, []), PROPERTIES)
        }

        when:
        Collection<BeanRegistration<?>> retained = stopRetaining(context, [changed])
        ApplicationContext last = start(retained, PROPERTIES + [(changed): '9'])
        Map<String, Object> next = beansOf(last)

        then:
        next.findAll { name, bean -> !bean.is(beans[name]) }.keySet() == released as Set

        cleanup:
        last?.close()

        where:
        [kept, change] << [[1, 2], [
            ['observed.client.timeout', ['unnamed', 'other']],
            ['observed.client.pool.size', ['unnamed', 'other', 'pool']],
            ['observed.servers.a.port', ['a']],
            ['observed.unrelated.value', ['other']]
        ]].combinations()
        changed = change[0]
        released = change[1]
    }

    @Unroll
    void "after #kept restart(s), a change under configuration that the configuration of a bean received releases it"() {
        given:
        ApplicationContext context = start(List.of(), PROPERTIES)
        Relay relay = context.getBean(Relay)
        kept.times {
            context = start(stopRetaining(context, []), PROPERTIES)
        }

        when:
        Collection<BeanRegistration<?>> retained = stopRetaining(context, ['observed.client.timeout'])
        ApplicationContext last = start(retained, PROPERTIES + ['observed.client.timeout': '9'])

        then:
        !last.getBean(Relay).is(relay)
        last.getBean(Relay).timeout == 9

        cleanup:
        last?.close()

        where:
        kept << [0, 1, 2]
    }

    void "a bean made on an adopted one is released with it, by a change of what the adopted one was made from"() {
        given: "a pool the second context adopts, and a session it makes on it"
        ApplicationContext first = start(List.of(), PROPERTIES)
        PoolUser pool = first.getBean(PoolUser)
        ApplicationContext second = start(stopRetaining(first, []), PROPERTIES)
        Session session = second.getBean(Session)

        expect:
        session.pool.is(pool)

        when:
        ApplicationContext third = start(stopRetaining(second, ['observed.client.pool.size']), PROPERTIES + ['observed.client.pool.size': '9'])

        then:
        third.getBean(PoolUser).size == 9
        third.getBean(Session).pool.is(third.getBean(PoolUser))

        cleanup:
        third?.close()
    }

    void "a change of what only its holder was made from keeps a bean the holder holds, after a restart that kept both"() {
        given:
        ApplicationContext first = start(List.of(), PROPERTIES)
        Session session = first.getBean(Session)
        PoolUser pool = session.pool
        ApplicationContext second = start(stopRetaining(first, []), PROPERTIES)

        when:
        ApplicationContext third = start(stopRetaining(second, ['observed.client.timeout']), PROPERTIES + ['observed.client.timeout': '9'])

        then:
        !third.getBean(Session).is(session)
        third.getBean(Session).timeout == 9
        third.getBean(PoolUser).is(pool)

        cleanup:
        third?.close()
    }

    @Unroll
    void "after #kept restart(s), a change of what one registration of an instance was made from releases it under all of them"() {
        given: "an instance registered twice, configured under one of its registrations and held under the other"
        ApplicationContext context = start(List.of(), PROPERTIES)
        EngineFactory.Reader reader = context.getBean(EngineFactory.Reader)
        WriterUser user = context.getBean(WriterUser)
        kept.times {
            context = start(stopRetaining(context, []), PROPERTIES)
        }

        expect:
        user.writer.is(reader)
        context.getBean(EngineFactory.Reader).is(reader)
        context.getBean(EngineFactory.Writer).is(reader)
        context.getBean(WriterUser).is(user)

        when:
        Collection<BeanRegistration<?>> retained = stopRetaining(context, ['observed.client.timeout'])
        ApplicationContext last = start(retained, PROPERTIES + ['observed.client.timeout': '9'])

        then:
        !retained*.bean.any { it.is(reader) || it.is(user) }
        last.getBean(EngineFactory.Reader).timeout() == 9
        last.getBean(EngineFactory.Writer).is(last.getBean(EngineFactory.Reader))
        last.getBean(WriterUser).writer.is(last.getBean(EngineFactory.Reader))

        cleanup:
        last?.close()

        where:
        kept << [0, 1, 2]
    }

    @Unroll
    void "after #kept restart(s), a change releases an instance that listeners replaced under the registration that was made from it"() {
        given:
        Map<String, Object> properties = PROPERTIES + ['observed.wrap-readers': 'true']
        ApplicationContext context = start(List.of(), properties)
        EngineFactory.Reader reader = context.getBean(EngineFactory.Reader)
        EngineFactory.Writer writer = context.getBean(EngineFactory.Writer)
        kept.times {
            context = start(stopRetaining(context, []), properties)
        }

        expect:
        ((ReaderWrapper.WrappedReader) reader).delegate().is(writer)
        context.getBean(EngineFactory.Writer).is(writer)

        when:
        Collection<BeanRegistration<?>> retained = stopRetaining(context, ['observed.client.timeout'])
        ApplicationContext last = start(retained, properties + ['observed.client.timeout': '9'])

        then:
        !retained*.bean.any { it.is(writer) }
        last.getBean(EngineFactory.Reader).timeout() == 9
        !last.getBean(EngineFactory.Writer).is(writer)

        cleanup:
        last?.close()

        where:
        kept << [0, 1]
    }

    void "a bean that listeners replaced is released by a change of its configuration after a restart that kept it"() {
        given:
        Map<String, Object> properties = PROPERTIES + ['observed.wrap-clients': 'true']
        ApplicationContext first = start(List.of(), properties)

        expect:
        first.getBean(Client, Qualifiers.byName('unnamed')).name == 'wrapped unnamed'

        when:
        Collection<BeanRegistration<?>> kept = stopRetaining(first, [])

        then: "the first restart keeps the client, as the listeners received it"
        kept*.bean.any { it instanceof Client && it.name == 'unnamed' }

        when:
        ApplicationContext second = start(kept, properties)
        Collection<BeanRegistration<?>> retained = stopRetaining(second, ['observed.client.timeout'])
        ApplicationContext third = start(retained, properties + ['observed.client.timeout': '9'])

        then:
        !retained*.bean.any { it instanceof Client }
        third.getBean(Client, Qualifiers.byName('unnamed')).value == 9

        cleanup:
        third?.close()
    }

    void "a retained @EachBean member exposed with @Bean(typed) only as another type is adopted, not destroyed"() {
        given:
        ApplicationContext first = start(List.of(), PROPERTIES)
        Endpoint a = first.getBean(Endpoint, Qualifiers.byName('a'))
        Endpoint b = first.getBean(Endpoint, Qualifiers.byName('b'))

        when:
        Collection<BeanRegistration<?>> retained = stopRetaining(first, ['observed.servers.b.port'])
        ApplicationContext second = start(retained, PROPERTIES + ['observed.servers.b.port': '7'])

        then: "the endpoint of the untouched entry is the same instance, found by the type it is exposed as"
        retained*.bean.any { it.is(a) }
        second.getBean(Endpoint, Qualifiers.byName('a')).is(a)

        and: "the endpoint of the changed entry is made again"
        !second.getBean(Endpoint, Qualifiers.byName('b')).is(b)

        cleanup:
        second?.close()
    }

    void "a bean holding a provider of configuration is not retained, since the provider resolves through the stopped context"() {
        given:
        ApplicationContext first = start(List.of(), PROPERTIES)
        ProviderUser user = first.getBean(ProviderUser)

        when:
        Collection<BeanRegistration<?>> retained = stopRetaining(first, [])

        then:
        !retained*.bean.any { it.is(user) }

        cleanup:
        start(retained, PROPERTIES).close()
    }

    void "a bean made from configuration of a class the restart replaces is not retained, as it may keep the instance"() {
        given:
        ApplicationContext first = start(List.of(), PROPERTIES)
        Map<String, Object> beans = beansOf(first)

        when: "the restart replaces the class of the client's configuration, as it would an application's class"
        Collection<BeanRegistration<?>> retained = ((DefaultBeanContext) first).stopRetaining(new PolicyRetentionCriteria(
            List.of(AnnotatedBeanRetentionPolicy.INSTANCE), { String prefix -> false }, { Class<?> type -> type == ClientSettings }))

        then: "the clients made from it are released, the beans made from other configuration kept"
        !retained*.bean.any { it.is(beans.unnamed) || it.is(beans.other) }
        retained*.bean.any { it.is(beans.a) }
        retained*.bean.any { it.is(beans.b) }

        cleanup:
        start(retained, PROPERTIES).close()
    }

    void "a bean made from configuration that a listener replaced with an instance of a class the restart replaces is not retained"() {
        given:
        ApplicationContext first = start(List.of(), PROPERTIES + ['observed.replace-settings': 'true'])
        Map<String, Object> beans = beansOf(first)

        when: "the restart replaces the class of the instance the listener returned, not the class of the definition"
        Collection<BeanRegistration<?>> retained = ((DefaultBeanContext) first).stopRetaining(new PolicyRetentionCriteria(
            List.of(AnnotatedBeanRetentionPolicy.INSTANCE), { String prefix -> false }, { Class<?> type -> type == SettingsReplacer.ReplacedSettings }))

        then:
        !retained*.bean.any { it.is(beans.unnamed) || it.is(beans.other) }
        retained*.bean.any { it.is(beans.a) }

        cleanup:
        start(retained, PROPERTIES).close()
    }

    private static Map<String, Object> beansOf(ApplicationContext context) {
        return [
            unnamed: context.getBean(Client, Qualifiers.byName('unnamed')),
            other  : context.getBean(Client, Qualifiers.byName('other')),
            pool   : context.getBean(PoolUser),
            a      : context.getBean(Connections.Connection, Qualifiers.byName('a')),
            b      : context.getBean(Connections.Connection, Qualifiers.byName('b'))
        ]
    }

    private static Collection<BeanRegistration<?>> stopRetaining(ApplicationContext context, List<String> changedKeys) {
        ConfigurationChange change = ConfigurationChange.ofKeys(changedKeys as Set<String>)
        return ((DefaultBeanContext) context).stopRetaining(new PolicyRetentionCriteria(List.of(AnnotatedBeanRetentionPolicy.INSTANCE),
            { String prefix -> change.touches(prefix) }, { false }))
    }

    private static ApplicationContext start(Collection<BeanRegistration<?>> retained, Map<String, Object> properties) {
        return ApplicationContext.builder()
            .properties(properties)
            .beanDependencyTrackingEnabled(true)
            .retainedRegistrations(retained)
            .start()
    }
}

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
package io.micronaut.kotlin.processing.beans

import io.micronaut.annotation.processing.test.AbstractKotlinCompilerSpec
import io.micronaut.core.beans.BeanIntrospection
import io.micronaut.core.reflect.exception.InstantiationException

/**
 * {@link BeanIntrospection#instantiateProvided(boolean, Object[], boolean[])} gives an argument that was not provided the Kotlin
 * default of its parameter, and passes a provided {@code null} as {@code null}.
 */
class ProvidedArgumentsIntrospectionSpec extends AbstractKotlinCompilerSpec {

    private static final String PERSON = '''
package test

import io.micronaut.core.annotation.Introspected

@Introspected
class Person(
    val name: String = "anonymous",
    val nickname: String? = "nick",
    val age: Int = 42,
    val email: String?,
    val active: Boolean = true
)
'''

    void "all arguments omitted take their defaults"() {
        given:
        BeanIntrospection introspection = buildBeanIntrospection('test.Person', PERSON)

        when:
        def person = introspection.instantiateProvided(true, [null, null, null, null, null] as Object[], [false, false, false, false, false] as boolean[])

        then:
        person.name == 'anonymous'
        person.nickname == 'nick'
        person.age == 42
        person.email == null
        person.active
    }

    void "some arguments omitted take their defaults and the provided ones are used"() {
        given:
        BeanIntrospection introspection = buildBeanIntrospection('test.Person', PERSON)

        when:
        def person = introspection.instantiateProvided(true, ['Fred', null, 7, 'fred@example.com', false] as Object[], [true, false, true, true, true] as boolean[])

        then:
        person.name == 'Fred'
        person.nickname == 'nick'
        person.age == 7
        person.email == 'fred@example.com'
        !person.active
    }

    void "the value of an argument that was not provided is ignored"() {
        given:
        BeanIntrospection introspection = buildBeanIntrospection('test.Person', PERSON)

        when:
        def person = introspection.instantiateProvided(true, ['ignored', 'ignored', 99, null, false] as Object[], [false, false, false, false, false] as boolean[])

        then:
        person.name == 'anonymous'
        person.nickname == 'nick'
        person.age == 42
        person.active
    }

    void "a provided null for a nullable parameter with a non-null default stays null"() {
        given:
        BeanIntrospection introspection = buildBeanIntrospection('test.Person', PERSON)

        when:
        def person = introspection.instantiateProvided(true, ['Fred', null, null, null, null] as Object[], [true, true, false, false, false] as boolean[])

        then:
        person.name == 'Fred'
        person.nickname == null
        person.age == 42

        when: 'the null is not marked as provided, or instantiate cannot tell'
        def withDefault = introspection.instantiateProvided(true, ['Fred', null, null, null, null] as Object[], [true, false, false, false, false] as boolean[])
        def legacy = introspection.instantiate(true, ['Fred', null, 42, null, true] as Object[])

        then:
        withDefault.nickname == 'nick'
        legacy.nickname == 'nick'
    }

    void "a provided null for a non-null parameter fails"() {
        given:
        BeanIntrospection introspection = buildBeanIntrospection('test.Person', PERSON)

        when: 'a parameter with a default counts as nullable to the introspection, so Kotlin checks it'
        introspection.instantiateProvided(strict, [null, null, null, null, null] as Object[], [true, false, false, false, false] as boolean[])

        then:
        def e = thrown(NullPointerException)
        e.message.contains('name')

        where:
        strict << [true, false]
    }

    void "the provided flags must match the arguments"() {
        given:
        BeanIntrospection introspection = buildBeanIntrospection('test.Person', PERSON)

        when:
        introspection.instantiateProvided(true, [null, null, null, null, null] as Object[], [false, false] as boolean[])

        then:
        thrown(InstantiationException)
    }

    void "more than 32 parameters use several masks"() {
        given:
        int count = 70
        String params = (0..<count).collect { i ->
            i % 2 == 0 ? "val p$i: String? = \"d$i\"" : "val p$i: Int = $i"
        }.join(',\n    ')
        BeanIntrospection introspection = buildBeanIntrospection('test.Wide', """
package test

import io.micronaut.core.annotation.Introspected

@Introspected
class Wide(
    $params
)
""")
        Object[] arguments = new Object[count]
        boolean[] provided = new boolean[count]
        // provided in each of the three masks: a null in the first, a value in the second, a null in the third
        provided[2] = true
        provided[33] = true
        arguments[33] = 1000
        provided[40] = true
        arguments[40] = 'given'
        provided[66] = true

        when:
        def wide = introspection.instantiateProvided(true, arguments, provided)

        then:
        wide.p0 == 'd0'
        wide.p1 == 1
        wide.p2 == null
        wide.p32 == 'd32'
        wide.p33 == 1000
        wide.p35 == 35
        wide.p40 == 'given'
        wide.p64 == 'd64'
        wide.p66 == null
        wide.p68 == 'd68'
        wide.p69 == 69
    }

    void "a class whose constructor declares no defaults behaves as before"() {
        given:
        BeanIntrospection introspection = buildBeanIntrospection('test.Plain', '''
package test

import io.micronaut.core.annotation.Introspected

@Introspected
class Plain(val name: String, val nickname: String?, val age: Int)
''')

        when:
        def plain = introspection.instantiateProvided(true, ['Fred', null, 7] as Object[], [true, true, true] as boolean[])

        then:
        plain.name == 'Fred'
        plain.nickname == null
        plain.age == 7

        when: 'an argument that was not provided is passed as null'
        def omitted = introspection.instantiateProvided(true, ['Fred', 'ignored', 7] as Object[], [true, false, true] as boolean[])

        then:
        omitted.nickname == null

        when:
        introspection.instantiateProvided(true, [null, null, 7] as Object[], [true, true, true] as boolean[])

        then:
        thrown(InstantiationException)
    }

    void "a data class whose parameters all have defaults"() {
        given:
        BeanIntrospection introspection = buildBeanIntrospection('test.Settings', '''
package test

import io.micronaut.core.annotation.Introspected

@Introspected
data class Settings(val host: String = "localhost", val port: Int = 8080, val path: String? = "/")
''')

        when:
        def omitted = introspection.instantiateProvided(true, [null, null, null] as Object[], [false, false, false] as boolean[])
        def nullPath = introspection.instantiateProvided(true, [null, 9000, null] as Object[], [false, true, true] as boolean[])

        then:
        omitted.host == 'localhost'
        omitted.port == 8080
        omitted.path == '/'
        nullPath.host == 'localhost'
        nullPath.port == 9000
        nullPath.path == null
    }

    void "a builder passes an argument set with withNull as null"() {
        given:
        BeanIntrospection introspection = buildBeanIntrospection('test.Person', PERSON)

        when: 'with(name, null) leaves the argument unset'
        def unset = introspection.builder().with('name', 'Fred').with('nickname', null).build()

        then:
        unset.name == 'Fred'
        unset.nickname == 'nick'
        unset.age == 42
        unset.active

        when:
        def explicit = introspection.builder().with('name', 'Fred').withNull('nickname').build()

        then:
        explicit.name == 'Fred'
        explicit.nickname == null
        explicit.age == 42
        explicit.active

        when: 'a value set afterwards replaces the null'
        def replaced = introspection.builder().withNull('nickname').with('nickname', 'Freddy').build()

        then:
        replaced.name == 'anonymous'
        replaced.nickname == 'Freddy'

        when: 'a null copied from an existing bean stays null once presence is tracked'
        def copied = introspection.builder().with(explicit).withNull('email').build()

        then:
        copied.name == 'Fred'
        copied.nickname == null

        when: 'by index'
        def builder = introspection.builder()
        def byIndex = builder.withNull(builder.indexOf('nickname')).build()

        then:
        byIndex.nickname == null
        byIndex.name == 'anonymous'

        when: 'a null for a non-null parameter'
        introspection.builder().withNull('name').build()

        then:
        thrown(NullPointerException)
    }

    void "a builder with several masks"() {
        given:
        int count = 40
        String params = (0..<count).collect { i -> "val p$i: String? = \"d$i\"" }.join(',\n    ')
        BeanIntrospection introspection = buildBeanIntrospection('test.Wide', """
package test

import io.micronaut.core.annotation.Introspected

@Introspected
class Wide(
    $params
)
""")

        when:
        def wide = introspection.builder().withNull('p1').with('p35', 'given').withNull('p38').build()

        then:
        wide.p0 == 'd0'
        wide.p1 == null
        wide.p35 == 'given'
        wide.p37 == 'd37'
        wide.p38 == null
        wide.p39 == 'd39'
    }

    void "a companion creator with defaults"() {
        given:
        BeanIntrospection introspection = buildBeanIntrospection('test.Holder', '''
package test

import io.micronaut.core.annotation.Creator
import io.micronaut.core.annotation.Introspected

@Introspected
class Holder private constructor(val name: String?, val size: Int) {
    companion object {
        @Creator
        fun create(name: String? = "guest", size: Int = 3): Holder = Holder(name, size)
    }
}
''')

        when:
        def omitted = introspection.instantiateProvided(true, [null, null] as Object[], [false, false] as boolean[])
        def explicitNull = introspection.instantiateProvided(true, [null, null] as Object[], [true, false] as boolean[])
        def given = introspection.instantiateProvided(true, ['Fred', 7] as Object[], [true, true] as boolean[])
        def noArgs = introspection.instantiate()
        def legacy = introspection.instantiate(true, [null, 7] as Object[])

        then:
        omitted.name == 'guest'
        omitted.size == 3
        explicitNull.name == null
        explicitNull.size == 3
        given.name == 'Fred'
        given.size == 7
        noArgs.name == 'guest'
        noArgs.size == 3
        legacy.name == 'guest'
        legacy.size == 7

        when:
        def built = introspection.builder().withNull('name').build()

        then:
        built.name == null
        built.size == 3
    }

    void "a JvmStatic companion creator and an internal constructor with defaults"() {
        given:
        BeanIntrospection introspection = buildBeanIntrospection('test.Holder', source)

        when:
        def omitted = introspection.instantiateProvided(true, [null, null] as Object[], [false, false] as boolean[])
        def explicitNull = introspection.instantiateProvided(true, [null, null] as Object[], [true, false] as boolean[])
        def noArgs = introspection.instantiate()

        then:
        omitted.name == 'guest'
        omitted.size == 3
        explicitNull.name == null
        explicitNull.size == 3
        noArgs.name == 'guest'
        noArgs.size == 3

        where:
        source << ['''
package test

import io.micronaut.core.annotation.Creator
import io.micronaut.core.annotation.Introspected

@Introspected
class Holder private constructor(val name: String?, val size: Int) {
    companion object {
        @JvmStatic
        @Creator
        fun create(name: String? = "guest", size: Int = 3): Holder = Holder(name, size)
    }
}
''', '''
package test

import io.micronaut.core.annotation.Introspected

@Introspected
class Holder internal constructor(val name: String? = "guest", val size: Int = 3)
''']
    }
}

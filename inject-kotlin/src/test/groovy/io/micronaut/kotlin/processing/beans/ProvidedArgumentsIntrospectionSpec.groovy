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

import static io.micronaut.core.beans.BeanIntrospection.FORCE_NULL

/**
 * A {@code null} argument gives its parameter the Kotlin default, and {@link BeanIntrospection#FORCE_NULL} passes
 * {@code null}.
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
        def person = introspection.instantiate(true, [null, null, null, null, null] as Object[])

        then:
        person.name == 'anonymous'
        person.nickname == 'nick'
        person.age == 42
        person.email == null
        person.active
    }

    void "some arguments omitted take their defaults and the given ones are used"() {
        given:
        BeanIntrospection introspection = buildBeanIntrospection('test.Person', PERSON)

        when:
        def person = introspection.instantiate(true, ['Fred', FORCE_NULL, null, 'fred@example.com', false] as Object[])

        then:
        person.name == 'Fred'
        person.nickname == null
        person.age == 42
        person.email == 'fred@example.com'
        !person.active
    }

    void "FORCE_NULL for a nullable parameter with a non-null default passes null"() {
        given:
        BeanIntrospection introspection = buildBeanIntrospection('test.Person', PERSON)

        when:
        def person = introspection.instantiate(true, ['Fred', FORCE_NULL, null, null, null] as Object[])
        def nonStrict = introspection.instantiate(false, ['Fred', FORCE_NULL, null, null, null] as Object[])
        def withDefault = introspection.instantiate(true, ['Fred', null, null, null, null] as Object[])

        then:
        person.name == 'Fred'
        person.nickname == null
        person.age == 42
        nonStrict.nickname == null
        withDefault.nickname == 'nick'
    }

    void "FORCE_NULL for a nullable parameter without a default passes null"() {
        given:
        BeanIntrospection introspection = buildBeanIntrospection('test.Person', PERSON)

        when:
        def person = introspection.instantiate(true, ['Fred', null, null, FORCE_NULL, null] as Object[])

        then:
        person.email == null
        person.nickname == 'nick'
    }

    void "FORCE_NULL for a non-null parameter fails"() {
        given:
        BeanIntrospection introspection = buildBeanIntrospection('test.Person', PERSON)

        when: 'a parameter with a default counts as nullable to the introspection, so Kotlin checks it'
        introspection.instantiate(strict, [FORCE_NULL, null, null, null, null] as Object[])

        then:
        def e = thrown(NullPointerException)
        e.message.contains('name')

        where:
        strict << [true, false]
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
        // given in each of the three masks: a null in the first, a value in the second, a null in the third
        arguments[2] = FORCE_NULL
        arguments[33] = 1000
        arguments[40] = 'given'
        arguments[66] = FORCE_NULL

        when:
        def wide = introspection.instantiate(true, arguments)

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

    void "a class whose constructor declares no defaults"() {
        given:
        BeanIntrospection introspection = buildBeanIntrospection('test.Plain', '''
package test

import io.micronaut.core.annotation.Introspected

@Introspected
class Plain(val name: String, val nickname: String?, val age: Int)
''')

        when:
        def plain = introspection.instantiate(true, ['Fred', FORCE_NULL, 7] as Object[])
        def omitted = introspection.instantiate(true, ['Fred', null, 7] as Object[])

        then:
        plain.name == 'Fred'
        plain.nickname == null
        plain.age == 7
        omitted.nickname == null

        when:
        introspection.instantiate(true, [FORCE_NULL, null, 7] as Object[])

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
        def omitted = introspection.instantiate(true, [null, null, null] as Object[])
        def nullPath = introspection.instantiate(true, [null, 9000, FORCE_NULL] as Object[])

        then:
        omitted.host == 'localhost'
        omitted.port == 8080
        omitted.path == '/'
        nullPath.host == 'localhost'
        nullPath.port == 9000
        nullPath.path == null
    }

    void "a builder passes an argument set to FORCE_NULL as null"() {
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
        def explicit = introspection.builder().with('name', 'Fred').with('nickname', FORCE_NULL).build()

        then:
        explicit.name == 'Fred'
        explicit.nickname == null
        explicit.age == 42
        explicit.active

        when: 'a value set afterwards replaces the null'
        def replaced = introspection.builder().with('nickname', FORCE_NULL).with('nickname', 'Freddy').build()

        then:
        replaced.name == 'anonymous'
        replaced.nickname == 'Freddy'

        when: 'a null copied from an existing bean stays null once presence is tracked'
        def copied = introspection.builder().with(explicit).with('email', FORCE_NULL).build()

        then:
        copied.name == 'Fred'
        copied.nickname == null

        when: 'by index'
        def builder = introspection.builder()
        int index = builder.indexOf('nickname')
        def byIndex = builder.with(index, builder.builderArguments[index], FORCE_NULL).build()

        then:
        byIndex.nickname == null
        byIndex.name == 'anonymous'

        when: 'a null for a non-null parameter'
        introspection.builder().with('name', FORCE_NULL).build()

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
        def wide = introspection.builder().with('p1', FORCE_NULL).with('p35', 'given').with('p38', FORCE_NULL).build()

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
        def omitted = introspection.instantiate(true, [null, null] as Object[])
        def explicitNull = introspection.instantiate(true, [FORCE_NULL, null] as Object[])
        def given = introspection.instantiate(true, ['Fred', 7] as Object[])
        def noArgs = introspection.instantiate()

        then:
        omitted.name == 'guest'
        omitted.size == 3
        explicitNull.name == null
        explicitNull.size == 3
        given.name == 'Fred'
        given.size == 7
        noArgs.name == 'guest'
        noArgs.size == 3

        when:
        def built = introspection.builder().with('name', FORCE_NULL).build()

        then:
        built.name == null
        built.size == 3
    }

    void "a JvmStatic companion creator and an internal constructor with defaults"() {
        given:
        BeanIntrospection introspection = buildBeanIntrospection('test.Holder', source)

        when:
        def omitted = introspection.instantiate(true, [null, null] as Object[])
        def explicitNull = introspection.instantiate(true, [FORCE_NULL, null] as Object[])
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

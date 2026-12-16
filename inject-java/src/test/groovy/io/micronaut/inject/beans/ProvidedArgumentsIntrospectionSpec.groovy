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
package io.micronaut.inject.beans

import io.micronaut.annotation.processing.test.AbstractTypeElementSpec
import io.micronaut.core.beans.BeanIntrospection
import io.micronaut.core.reflect.exception.InstantiationException

/**
 * A Java type declares no parameter defaults: stating which arguments were provided changes nothing but what
 * happens to the value of an argument that was not provided, which is ignored.
 */
class ProvidedArgumentsIntrospectionSpec extends AbstractTypeElementSpec {

    private static final String PERSON = '''
package test;

import io.micronaut.core.annotation.Introspected;
import org.jspecify.annotations.Nullable;

@Introspected
record Person(String name, @Nullable String nickname, int age) {
}
'''

    void "instantiate with provided arguments behaves as instantiate for a type without defaults"() {
        given:
        BeanIntrospection introspection = buildBeanIntrospection('test.Person', PERSON)

        when:
        def person = introspection.instantiateProvided(true, ['Fred', null, 7] as Object[], [true, true, true] as boolean[])
        def omitted = introspection.instantiateProvided(true, ['Fred', 'ignored', 7] as Object[], [true, false, true] as boolean[])

        then:
        person.name() == 'Fred'
        person.nickname() == null
        person.age() == 7
        omitted.nickname() == null

        when: 'an omitted primitive receives its zero value'
        def noAge = introspection.instantiateProvided(true, ['Fred', null, null] as Object[], [true, true, false] as boolean[])
        def ignoredAge = introspection.instantiateProvided(true, ['Fred', null, 99] as Object[], [true, true, false] as boolean[])

        then:
        noAge.age() == 0
        ignoredAge.age() == 0

        when: 'the arguments come in an array of a narrower type'
        def fromStrings = introspection.instantiateProvided(true, ['Fred', null, null] as String[], [true, true, false] as boolean[])

        then:
        fromStrings.name() == 'Fred'
        fromStrings.age() == 0

        when:
        introspection.instantiateProvided(true, [null, null, 7] as Object[], [true, true, true] as boolean[])

        then:
        thrown(InstantiationException)
    }

    void "a builder accepts withNull for a type without defaults"() {
        given:
        BeanIntrospection introspection = buildBeanIntrospection('test.Person', PERSON)

        when:
        def person = introspection.builder().with('name', 'Fred').with('nickname', 'Freddy').withNull('nickname').with('age', 7).build()

        then:
        person.name() == 'Fred'
        person.nickname() == null
        person.age() == 7
    }
}

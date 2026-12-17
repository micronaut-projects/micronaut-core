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
import io.micronaut.core.beans.BeanIntrospectionProviders
import io.micronaut.core.beans.BeanIntrospectionReference
import io.micronaut.core.beans.BeanIntrospectionsProvider
import io.micronaut.core.naming.NameUtils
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

    void "a type created only by its own builder keeps the builder's default for an omitted argument"() {
        given:
        // the introspection of the builder is found through BeanIntrospection.getIntrospection, which cannot
        // list the in-memory class loader of this harness: point it at the generated introspections
        ClassLoader classLoader = buildClassLoader('test.Contact', CONTACT)
        BeanIntrospectionsProvider originalProvider = BeanIntrospectionProviders.get()
        List<String> names = ['test.Contact', 'test.Contact$Builder'].collect { introspectionNameFor(it) }
        BeanIntrospectionProviders.set({ ClassLoader loader ->
            if (loader != classLoader) {
                return originalProvider.provide(loader)
            }
            return names.collect { (BeanIntrospectionReference<Object>) loader.loadClass(it).newInstance() }
        } as BeanIntrospectionsProvider)
        BeanIntrospection introspection = (BeanIntrospection) classLoader.loadClass(introspectionNameFor('test.Contact')).newInstance()

        when:
        def omitted = introspection.instantiateProvided(true, ['Fred', 'ignored'] as Object[], [true, false] as boolean[])
        def explicit = introspection.instantiateProvided(true, ['Fred', null] as Object[], [true, true] as boolean[])
        def legacy = introspection.instantiate(true, ['Fred', null] as Object[])

        then:
        omitted.name == 'Fred'
        omitted.nickname == 'nick'
        explicit.nickname == null
        legacy.nickname == null

        when: 'presence from the builder'
        def unset = introspection.builder().withNull('name').withNull('unknown').build()

        then:
        unset.name == null
        unset.nickname == 'nick'

        when:
        introspection.builder().withNull(5)

        then:
        thrown(IndexOutOfBoundsException)

        cleanup:
        BeanIntrospectionProviders.set(originalProvider)
    }

    void "instantiate with provided arguments for a type without constructor arguments"() {
        given:
        BeanIntrospection introspection = buildBeanIntrospection('test.Empty', '''
package test;

@io.micronaut.core.annotation.Introspected
public class Empty {
}
''')

        expect:
        introspection.instantiateProvided(true, [] as Object[], [] as boolean[]) != null

        when:
        introspection.instantiateProvided(true, [] as Object[], [true] as boolean[])

        then:
        thrown(InstantiationException)
    }

    private static final String CONTACT = '''
package test;

import io.micronaut.core.annotation.Introspected;
import org.jspecify.annotations.Nullable;

@Introspected(builder = @Introspected.IntrospectionBuilder(builderClass = Contact.Builder.class))
public final class Contact {
    private final String name;
    private final @Nullable String nickname;

    private Contact(String name, @Nullable String nickname) {
        this.name = name;
        this.nickname = nickname;
    }

    public String getName() {
        return name;
    }

    public @Nullable String getNickname() {
        return nickname;
    }

    public static final class Builder {
        private String name = "anonymous";
        private @Nullable String nickname = "nick";

        public Builder name(@Nullable String name) {
            this.name = name;
            return this;
        }

        public Builder nickname(@Nullable String nickname) {
            this.nickname = nickname;
            return this;
        }

        public Contact build() {
            return new Contact(name, nickname);
        }
    }
}
'''

    private static String introspectionNameFor(String beanClassName) {
        "${NameUtils.getPackageName(beanClassName)}.\$${NameUtils.getSimpleName(beanClassName)}\$Introspection"
    }
}

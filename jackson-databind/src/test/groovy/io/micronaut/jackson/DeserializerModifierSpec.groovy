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
package io.micronaut.jackson

import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Requires
import io.micronaut.core.annotation.Introspected
import io.micronaut.core.annotation.Order
import jakarta.inject.Singleton
import spock.lang.Issue
import spock.lang.Specification
import spock.lang.Unroll
import tools.jackson.core.JsonParser
import tools.jackson.databind.BeanDescription
import tools.jackson.databind.DeserializationConfig
import tools.jackson.databind.DeserializationContext
import tools.jackson.databind.ObjectMapper
import tools.jackson.databind.ValueDeserializer
import tools.jackson.databind.deser.ValueDeserializerModifier
import tools.jackson.databind.deser.std.DelegatingDeserializer
import tools.jackson.databind.module.SimpleModule

@Issue("https://github.com/micronaut-projects/micronaut-core/issues/3600")
class DeserializerModifierSpec extends Specification {

    @Unroll
    void "deserializer modifier beans are applied with bean-introspection-creators=#creators"() {
        given:
        ApplicationContext context = ApplicationContext.run([
                'spec.name'                           : 'DeserializerModifierSpec',
                'jackson.bean-introspection-creators': creators
        ])

        when:
        Book book = context.getBean(ObjectMapper).readValue('{"title":"It"}', Book)

        then: "both beans are applied, and the one with the highest precedence is applied last"
        book.title == 'It[second][first]'

        cleanup:
        context.close()

        where:
        creators << [true, false]
    }

    void "deserializer modifier beans are applied after those registered by a module bean"() {
        given:
        ApplicationContext context = ApplicationContext.run([
                'spec.name'     : 'DeserializerModifierSpec',
                'module.enabled': true
        ])

        when:
        Book book = context.getBean(ObjectMapper).readValue('{"title":"It"}', Book)

        then:
        book.title == 'It[module][second][first]'

        cleanup:
        context.close()
    }

    @Introspected
    static class Book {
        String title
    }

    static class SuffixModifier extends ValueDeserializerModifier {
        private final String suffix

        SuffixModifier(String suffix) {
            this.suffix = suffix
        }

        @Override
        ValueDeserializer<?> modifyDeserializer(DeserializationConfig config, BeanDescription.Supplier beanDesc, ValueDeserializer<?> deserializer) {
            beanDesc.beanClass == Book ? new SuffixDeserializer(deserializer, suffix) : deserializer
        }
    }

    static class SuffixDeserializer extends DelegatingDeserializer {
        private final String suffix

        SuffixDeserializer(ValueDeserializer<?> delegate, String suffix) {
            super(delegate)
            this.suffix = suffix
        }

        @Override
        protected ValueDeserializer<?> newDelegatingInstance(ValueDeserializer<?> newDelegatee) {
            new SuffixDeserializer(newDelegatee, suffix)
        }

        @Override
        Object deserialize(JsonParser p, DeserializationContext ctxt) {
            Book book = (Book) super.deserialize(p, ctxt)
            book.title += "[$suffix]"
            book
        }
    }

    @Singleton
    @Order(1)
    @Requires(property = 'spec.name', value = 'DeserializerModifierSpec')
    static class FirstModifier extends SuffixModifier {
        FirstModifier() {
            super('first')
        }
    }

    @Singleton
    @Order(2)
    @Requires(property = 'spec.name', value = 'DeserializerModifierSpec')
    static class SecondModifier extends SuffixModifier {
        SecondModifier() {
            super('second')
        }
    }

    @Singleton
    @Requires(property = 'spec.name', value = 'DeserializerModifierSpec')
    @Requires(property = 'module.enabled', value = 'true')
    static class ModifierModule extends SimpleModule {
        ModifierModule() {
            super('modifier-module')
            setDeserializerModifier(new SuffixModifier('module'))
        }
    }
}

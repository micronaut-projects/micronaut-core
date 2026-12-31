/*
 * Copyright 2017-2019 original authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.micronaut.json.bind

import com.fasterxml.jackson.annotation.JsonCreator
import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import com.fasterxml.jackson.annotation.JsonProperty
import groovy.transform.EqualsAndHashCode
import groovy.transform.ToString
import io.micronaut.context.ApplicationContext
import io.micronaut.core.annotation.Introspected
import io.micronaut.core.convert.ConversionService
import io.micronaut.core.convert.exceptions.ConversionErrorException
import io.micronaut.context.BeanProvider
import io.micronaut.jackson.databind.JacksonDatabindMapper
import io.micronaut.json.JsonConfiguration
import tools.jackson.core.JsonGenerator
import tools.jackson.databind.ObjectMapper
import tools.jackson.databind.SerializationContext
import tools.jackson.databind.ValueSerializer
import tools.jackson.databind.module.SimpleModule
import spock.lang.AutoCleanup
import spock.lang.Shared
import spock.lang.Specification
import spock.lang.Unroll

/**
 * @author Graeme Rocher
 * @since 1.0
 */
class JsonBeanPropertyBinderSpec extends Specification {

    @Shared @AutoCleanup ApplicationContext context = ApplicationContext.run()

    @Unroll
    void "test bind map properties to object"() {
        given:
        JsonBeanPropertyBinder binder = context.getBean(JsonBeanPropertyBinder)
        def result = binder.bind(type.newInstance(), map)

        expect:
        result == expected

        where:
        type   | map                                                                                            | expected
        Author | ['name': 'Stephen King', 'publisher.name': 'Blah']                                             | new Author(name: "Stephen King", publisher: new Publisher(name: "Blah"))
        Book   | ['authors[0].name': 'Stephen King', 'authors[0].publisher.name': 'Blah']                       | new Book(authors: [new Author(name: "Stephen King", publisher: new Publisher(name: 'Blah'))])
        Book   | ['authorsByInitials[SK].name': 'Stephen King', 'authorsByInitials[SK].publisher.name': 'Blah'] | new Book(authorsByInitials: [SK: new Author(name: "Stephen King", publisher: new Publisher(name: 'Blah'))])
        Book   | ['title': 'The Stand', url: 'http://foo.com']                                                  | new Book(title: "The Stand", url: new URL("http://foo.com"))
        Book   | ['authors[0].name': 'Stephen King']                                                            | new Book(authors: [new Author(name: "Stephen King")])
        Book   | ['authors[0].name': 'Stephen King', 'authors[0].age': 60]                                      | new Book(authors: [new Author(name: "Stephen King", age: 60)])
        Book   | ['authors[0].name': 'Stephen King', 'authors[0].age': 60,
                  'authors[1].name': 'JRR Tolkien', 'authors[1].age': 110]                                      | new Book(authors: [new Author(name: "Stephen King", age: 60), new Author(name: "JRR Tolkien", age: 110)])
        Book   | ['authorsByInitials[SK].name' : 'Stephen King', 'authorsByInitials[SK].age': 60,
                  'authorsByInitials[JRR].name': 'JRR Tolkien', 'authorsByInitials[JRR].age': 110]              | new Book(authorsByInitials: [SK: new Author(name: "Stephen King", age: 60), JRR: new Author(name: "JRR Tolkien", age: 110)])

    }

    void "test convert map to immutable object"() {
        when:
        def mapToObjectConverter = context.getBean(ConversionService)
        def optional = mapToObjectConverter.convert(['first_name': 'Todd'], ImmutablePerson)

        then:
        optional.isPresent()
        optional.get() instanceof ImmutablePerson
        optional.get().firstName == 'Todd'
    }

    @EqualsAndHashCode
    @ToString
    static class Book {
        String title
        URL url

        List<Author> authors = []
        Map<String, Author> authorsByInitials = [:]
    }

    @EqualsAndHashCode
    @ToString
    static class Author {
        String name
        Integer age

        Publisher publisher
    }

    @EqualsAndHashCode
    @ToString
    static class Publisher {
        String name
    }


    @Introspected
    static class ImmutablePerson {

        @JsonProperty("first_name")
        private String firstName

        @JsonCreator
        ImmutablePerson(@JsonProperty("first_name") String firstName) {
            this.firstName = firstName
        }

        String getFirstName() {
            return firstName
        }
    }

    void 'a flat form value is written through the serializers of the mapper'() {
        given:
        def objectMapper = context.getBean(ObjectMapper).rebuild().addModule(new SimpleModule() {
            {
                addSerializer(String, new UpperCaseSerializer())
            }
        }).build()
        def binder = new JsonBeanPropertyBinder(new JacksonDatabindMapper(objectMapper), context.getBean(JsonConfiguration),
            { throw new UnsupportedOperationException() } as BeanProvider<JsonBeanPropertyBinderExceptionHandler>)

        expect:
        binder.bind(new Publisher(), ['name': 'Blah']).name == 'BLAH'
        binder.bind(new Author(), ['name': 'Blah', 'publisher.name': 'Blah']).publisher.name == 'BLAH'
    }

    static class UpperCaseSerializer extends ValueSerializer<String> {
        @Override
        void serialize(String value, JsonGenerator gen, SerializationContext ctxt) {
            gen.writeString(value.toUpperCase(Locale.ROOT))
        }
    }

    void 'mapping exceptions have proper metadata'() {
        given:
        JsonBeanPropertyBinder binder = context.getBean(JsonBeanPropertyBinder)

        when:
        binder.bind(FailingType, ['foo': '123blob'])

        then:
        def e = thrown ConversionErrorException

        expect:
        e.argument.type == int
        e.argument.name == 'foo'
        e.conversionError.originalValue == Optional.of('123blob')
    }

    static class FailingType {
        int foo
    }
}

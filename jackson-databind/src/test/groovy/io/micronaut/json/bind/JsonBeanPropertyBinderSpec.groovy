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

import com.fasterxml.jackson.annotation.JsonAnySetter
import com.fasterxml.jackson.annotation.JsonCreator
import com.fasterxml.jackson.annotation.JsonIgnore
import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import com.fasterxml.jackson.annotation.JsonProperty
import groovy.transform.EqualsAndHashCode
import groovy.transform.ToString
import io.micronaut.context.ApplicationContext
import io.micronaut.core.annotation.Introspected
import io.micronaut.core.convert.ConversionContext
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

    @Unroll
    void "bind indexed values #map to #type.simpleName"() {
        given:
        ConversionService conversionService = context.getBean(ConversionService)

        expect:
        conversionService.convertRequired(map, type) == expected

        where:
        type              | map                                                  | expected
        IndexedValues     | ['messages[0]': 'a', 'messages[1]': 'b']             | new IndexedValues(messages: ['0': 'a', '1': 'b'])
        IndexedValues     | ['messages[en]': 'a', 'messages[es]': 'b']           | new IndexedValues(messages: [en: 'a', es: 'b'])
        IndexedValues     | ['messages[500]': 'a']                               | new IndexedValues(messages: ['500': 'a'])
        IndexedValues     | ['tags[1]': 'b', 'tags[0]': 'a']                     | new IndexedValues(tags: ['a', 'b'])
        IndexedValues     | ['tags[1]': 'b']                                     | new IndexedValues(tags: [null, 'b'])
        IndexedValues     | ['messages[0]': 'a', 'tags[0]': 'b']                 | new IndexedValues(messages: ['0': 'a'], tags: ['b'])
        IndexedValues     | ['lists[0]': ['a', 'b'], 'lists[1]': 'c']            | new IndexedValues(lists: ['0': ['a', 'b'], '1': ['c']])
        IndexedValues     | ['renamed_values[0]': 'a', 'tags[0]': 'b']           | new IndexedValues(renamed: ['0': 'a'], tags: ['b'])
        IndexedValues     | ['children[0].messages[0]': 'a']                     | new IndexedValues(children: [new IndexedValues(messages: ['0': 'a'])])
        IndexedValues     | ['childrenById[7].tags[0]': 'a']                     | new IndexedValues(childrenById: ['7': new IndexedValues(tags: ['a'])])
        IndexedValues     | ['tags[]': 'a']                                      | new IndexedValues()
        NotIntrospected   | ['messages[0]': 'a', 'messages[1]': 'b']             | new NotIntrospected(messages: ['0': 'a', '1': 'b'])
        NotIntrospected   | ['messages[en]': 'a']                                | new NotIntrospected(messages: [en: 'a'])
        NotIntrospected   | ['tags[0]': 'a', 'tags[1]': 'b']                     | new NotIntrospected(tags: ['a', 'b'])
        NotIntrospected   | ['messages[500]': 'a']                               | new NotIntrospected(messages: ['500': 'a'])
        NotIntrospected   | ['messages[2]': 'a', 'messages[en]': 'b']            | new NotIntrospected(messages: ['2': 'a', en: 'b'])
        NotIntrospected   | ['messages[01]': 'a', 'messages[1]': 'b', 'messages[en]': 'c'] | new NotIntrospected(messages: ['01': 'a', '1': 'b', en: 'c'])
        NotIntrospected   | ['messages[0]': 'a', 'tags[0]': 'b']                 | new NotIntrospected(messages: ['0': 'a'], tags: ['b'])
        NotIntrospected   | ['children[0].messages[0]': 'a']                     | new NotIntrospected(children: [new NotIntrospected(messages: ['0': 'a'])])
        NotIntrospected   | ['any[01]': 'a', 'any[1]': 'b', 'any[en]': 'c']      | new NotIntrospected(any: ['01': 'a', '1': 'b', en: 'c'])
        NotIntrospected   | ['any[500]': 'a', 'any[en]': 'b']                    | new NotIntrospected(any: ['500': 'a', en: 'b'])
        NotIntrospected   | ['any[en]': 'b', 'any[500]': 'a']                    | new NotIntrospected(any: ['500': 'a', en: 'b'])
        NotIntrospected   | ['any[1].x': 'b', 'any[0].x': 'a']                   | new NotIntrospected(any: [[x: 'a'], [x: 'b']])
        NotIntrospected   | ['any': 'a', 'any[1].x': 'b']                        | new NotIntrospected(any: ['a', [x: 'b']])
        NotIntrospected   | ['any': 'a', 'any[1]': 'b']                          | new NotIntrospected(any: ['a', 'b'])
        NotIntrospected   | ['tags': 'a', 'tags[1]': 'b']                        | new NotIntrospected(tags: ['a', 'b'])
        AnySetter         | ['labels[0]': 'a', 'labels[500]': 'b']               | new AnySetter(values: [labels: ['0': 'a', '500': 'b']])
        AnySetterField    | ['labels[0]': 'a', 'name': 'b']                      | new AnySetterField(name: 'b', values: [labels: ['0': 'a']])
        NotIntrospected   | ['any[0]': 'a', 'any[1]': 'b']                       | new NotIntrospected(any: ['a', 'b'])
        NotIntrospected   | ['messages[en]': 'b', 'messages[2]': 'a']            | new NotIntrospected(messages: ['2': 'a', en: 'b'])
        IndexedValues     | ['messages[en-US]': 'a', 'messages[enUS]': 'b']      | new IndexedValues(messages: ['en-US': 'a', enUS: 'b'])
        IndexedValues     | ['children-by-id[a-b].children-by-id[c-d].tags[0]': 'a'] | new IndexedValues(childrenById: ['a-b': new IndexedValues(childrenById: ['c-d': new IndexedValues(tags: ['a'])])])
    }

    void "an existing #type.simpleName is updated with #map"() {
        given:
        JsonBeanPropertyBinder binder = context.getBean(JsonBeanPropertyBinder)
        def conversionContext = ConversionContext.of(type)

        expect:
        binder.bind(type.newInstance(), map.entrySet()) == expected
        binder.bind(type.newInstance(), conversionContext, map.entrySet()) == expected
        conversionContext.lastError.empty

        where:
        type            | map                                       | expected
        IndexedValues   | ['messages[0]': 'a', 'tags[0]': 'b']      | new IndexedValues(messages: ['0': 'a'], tags: ['b'])
        NotIntrospected | ['messages[0]': 'a', 'messages[500]': 'b'] | new NotIntrospected(messages: ['0': 'a', '500': 'b'])
        NotIntrospected | ['tags[0]': 'a']                          | new NotIntrospected(tags: ['a'])
        NotIntrospected | ['messages[0]': 'a', 'tags[0]': 'b']      | new NotIntrospected(messages: ['0': 'a'], tags: ['b'])
    }

    void "an update calls the setter of an indexed property once"() {
        given:
        JsonBeanPropertyBinder binder = context.getBean(JsonBeanPropertyBinder)
        SetterCounter.calls = 0

        when:
        def updated = binder.bind(new SetterCounter(), ['tags[0]': 'a'].entrySet())

        then:
        updated.tags == ['a']
        SetterCounter.calls == 1
    }

    @EqualsAndHashCode
    @ToString
    static class AnySetter {
        @JsonIgnore
        Map<String, Map<String, String>> values = [:]

        @JsonAnySetter
        void put(String name, Map<String, String> value) {
            values[name] = value
        }
    }

    @EqualsAndHashCode
    @ToString
    static class AnySetterField {
        String name

        @JsonAnySetter
        public Map<String, Map<String, String>> values = [:]
    }

    static class SetterCounter {
        static int calls
        private List<String> tags

        List<String> getTags() {
            return tags
        }

        void setTags(List<String> tags) {
            calls++
            this.tags = tags
        }
    }

    void "the index of a list element of #type.simpleName is limited in #property"() {
        when:
        context.getBean(ConversionService).convertRequired([(property + '[999]'): 'a'], type)

        then:
        def e = thrown(ConversionErrorException)
        e.message.contains('Array index 999 exceeds the maximum allowed threshold of 100')

        where:
        type            | property
        IndexedValues   | 'tags'
        NotIntrospected | 'tags'
        NotIntrospected | 'any'
    }

    @Introspected
    @EqualsAndHashCode
    @ToString
    static class IndexedValues {
        Map<String, String> messages
        List<String> tags
        Map<String, List<String>> lists
        @JsonProperty("renamed_values")
        Map<String, String> renamed
        List<IndexedValues> children
        Map<String, IndexedValues> childrenById
    }

    @EqualsAndHashCode
    @ToString
    static class NotIntrospected {
        Map<String, String> messages
        List<String> tags
        List<NotIntrospected> children
        Object any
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

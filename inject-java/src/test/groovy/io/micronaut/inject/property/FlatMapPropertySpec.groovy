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
package io.micronaut.inject.property

import io.micronaut.annotation.processing.test.AbstractTypeElementSpec
import io.micronaut.context.ApplicationContext
import io.micronaut.context.env.PropertySource
import io.micronaut.core.convert.format.MapFormat
import io.micronaut.core.naming.conventions.StringConvention
import io.micronaut.core.type.Argument
import io.micronaut.inject.annotation.MutableAnnotationMetadata
import spock.lang.Issue

import java.time.Duration
import java.util.concurrent.TimeUnit

@Issue('https://github.com/micronaut-projects/micronaut-core/issues/8800')
class FlatMapPropertySpec extends AbstractTypeElementSpec {

    private static final Map<String, Object> JPA = [
            'jpa.default.properties.hibernate.hbm2ddl.auto': 'update',
            'jpa.default.properties.hibernate.show_sql'    : true
    ]

    void "test the injected map of the guide"() {
        given:
        def context = buildContext('test.Test', '''
package test;

import io.micronaut.context.annotation.Property;
import io.micronaut.core.convert.format.MapFormat;
import io.micronaut.core.naming.conventions.StringConvention;
import jakarta.inject.Singleton;
import java.util.Map;

@Singleton
class Test {
    @Property(name = "jpa.default.properties")
    @MapFormat(keyFormat = StringConvention.RAW)
    public Map<String, String> raw;

    @Property(name = "jpa.default.properties")
    public Map<String, String> strings;

    @Property(name = "jpa.default.properties")
    public Map<String, Object> objects;

    @Property(name = "jpa.default.properties")
    @MapFormat(transformation = MapFormat.MapTransformation.NESTED)
    public Map<String, String> nested;
}
''', false, JPA)
        def bean = getBean(context, 'test.Test')

        expect:
        bean.raw == ['hibernate.hbm2ddl.auto': 'update', 'hibernate.show_sql': 'true']
        bean.strings == ['hibernate.hbm2ddl.auto': 'update', 'hibernate.show-sql': 'true']
        bean.objects == [hibernate: [hbm2ddl: [auto: 'update'], 'show-sql': true]]
        !bean.nested.containsKey('hibernate.hbm2ddl.auto')

        cleanup:
        context.close()
    }

    void "test a map of simple values of configuration properties is flat"() {
        given:
        def context = buildContext('test.Config', '''
package test;

import io.micronaut.context.annotation.ConfigurationProperties;
import java.util.Map;

@ConfigurationProperties("my")
class Config {
    private Map<String, Integer> limits;

    public Map<String, Integer> getLimits() {
        return limits;
    }

    public void setLimits(Map<String, Integer> limits) {
        this.limits = limits;
    }
}
''', true, ['my.limits.one': '1', 'my.limits.nested.two': '2', 'my.limits.nested.text': 'abc'])

        expect: 'a value that is not a number is left out, as before'
        context.getBean(context.classLoader.loadClass('test.Config')).limits == [one: 1, 'nested.two': 2]

        cleanup:
        context.close()
    }

    void "test which maps are flat"() {
        given:
        ApplicationContext context = ApplicationContext.run([
                'my.map.top'        : value,
                'my.map.nested.deep': value
        ])

        expect:
        context.getProperty('my.map', Argument.mapOf(String, type)).get() == expected

        cleanup:
        context.close()

        where:
        type     | value     || expected
        String   | 'a'       || [top: 'a', 'nested.deep': 'a']
        Boolean  | 'true'    || [top: true, 'nested.deep': true]
        Duration | '5s'      || [top: Duration.ofSeconds(5), 'nested.deep': Duration.ofSeconds(5)]
        TimeUnit | 'SECONDS' || [top: TimeUnit.SECONDS, 'nested.deep': TimeUnit.SECONDS]
        Object   | 'a'       || [top: 'a', nested: [deep: 'a']]
        Map      | [x: 'a']  || [top: [x: 'a'], nested: [deep: [x: 'a']]]
    }

    void "test a map of simple values is flat however the configuration nests it"() {
        given:
        ApplicationContext context = ApplicationContext.run(configuration as Map<String, Object>)

        expect:
        context.getProperty('my.map', Argument.mapOf(String, String)).get() == [top: 'a', 'nested.deep': 'b', 'nested.more.deep': 'c']

        cleanup:
        context.close()

        where:
        configuration << [
                ['my.map.top': 'a', 'my.map.nested.deep': 'b', 'my.map.nested.more.deep': 'c'],
                ['my.map.top': 'a', 'my.map.nested': [deep: 'b', more: [deep: 'c']]],
                ['my.map': [top: 'a', nested: [deep: 'b', more: [deep: 'c']]]],
                [my: [map: [top: 'a', nested: [deep: 'b', more: [deep: 'c']]]]]
        ]
    }

    void "test a property and one nested below it are both in the map"() {
        given:
        ApplicationContext context = ApplicationContext.run(['my.map.one': 'a', 'my.map.one.two': 'b'])

        expect:
        context.getProperty('my.map', Argument.mapOf(String, String)).get() == [one: 'a', 'one.two': 'b']

        cleanup:
        context.close()
    }

    void "test a property set later wins over the same one in a nested map"() {
        given:
        ApplicationContext context = ApplicationContext.builder()
                .propertySources(
                        PropertySource.of('low', low as Map<String, Object>, 1),
                        PropertySource.of('high', high as Map<String, Object>, 2))
                .start()

        expect:
        context.getProperty('my.map', Argument.mapOf(String, String)).get() == ['nested.deep': 'c', 'nested.other': 'b']

        cleanup:
        context.close()

        where:
        low                                             | high
        ['my.map.nested': [deep: 'a', other: 'b']]      | ['my.map.nested.deep': 'c']
        ['my.map': [nested: [deep: 'a', other: 'b']]]   | ['my.map.nested.deep': 'c']
        ['my.map.nested.deep': 'a']                     | ['my.map.nested': [deep: 'c', other: 'b']]
        ['my.map.nested.deep': 'a']                     | ['my.map': [nested: [deep: 'c', other: 'b']]]
    }

    void "test placeholders are resolved however the configuration nests them"() {
        given:
        ApplicationContext context = ApplicationContext.run(['the.port': 8080] + configuration as Map<String, Object>)

        expect:
        context.getProperty('my.map', Argument.mapOf(String, Integer)).get() == ['nested.port': 8080]
        context.getProperty('my.map', Argument.mapOf(String, String)).get() == ['nested.port': '8080']

        cleanup:
        context.close()

        where:
        configuration << [
                ['my.map.nested.port': '${the.port}'],
                ['my.map.nested': [port: '${the.port}']],
                ['my.map': [nested: [port: '${the.port}']]]
        ]
    }

    void "test a placeholder that stands for a map is flat too"() {
        given:
        ApplicationContext context = ApplicationContext.run([
                'defaults': [port: 8080, more: '${others}'],
                'others'  : [size: 5]
        ] + configuration as Map<String, Object>)

        expect:
        context.getProperty('my.map', Argument.mapOf(String, Integer)).get() == ['server.port': 8080, 'server.more.size': 5]

        cleanup:
        context.close()

        where:
        configuration << [
                ['my.map.server': '${defaults}'],
                ['my.map': [server: '${defaults}']]
        ]
    }

    void "test the property written last wins"() {
        given:
        ApplicationContext context = ApplicationContext.builder()
                .propertySources(
                        PropertySource.of('low', [defaults: [port: 8080]] + low as Map<String, Object>, 1),
                        PropertySource.of('high', high as Map<String, Object>, 2))
                .start()

        expect: 'the same when read again'
        context.getProperty('my.map', Argument.mapOf(String, Integer)).get() == expected
        context.getProperty('my.map', Argument.mapOf(String, Integer)).get() == expected

        cleanup:
        context.close()

        where:
        low                                | high                                 || expected
        ['my.map': [server: '${defaults}']]| ['my.map.server.port': 9090]         || ['server.port': 9090]
        ['my.map.server': '${defaults}']   | ['my.map.server.port': 9090]         || ['server.port': 9090]
        ['my.map': '${defaults}']          | ['my.map.port': 9090]                || [port: 9090]
        ['my.map.port': 9090]              | ['my.map': '${defaults}']            || [port: 8080]
        ['my.map': [port: 1, list: [1]]]   | ['my.map.other': 2]                  || [port: 1, list: 1, other: 2]
        ['my.map': [a: 1]]                 | ['my.map': [b: 2]]                   || [b: 2]
        ['my.map': [port: '${missing}']]   | ['my.map.port': 9090]                || [port: 9090]
        ['my.map.port': '${missing}']      | ['my.map': [port: 9090]]             || [port: 9090]
        ['my.map': [a: [b: 1]]]            | ['my.map[a][b]': 2]                  || ['a.b': 2]
        ['my.map': [a: [b: 1]]]            | ['my.map.a[b]': 2]                   || ['a.b': 2]
        ['my.map.a.b': 1]                  | ['my.map.a[b]': 2]                   || ['a.b': 2]
    }

    void "test an indexed key is written after the properties before it"() {
        given:
        ApplicationContext context = ApplicationContext.builder()
                .propertySources(
                        PropertySource.of('low', ['my.map': [a: 1, c: 1]] as Map<String, Object>, 1),
                        PropertySource.of('middle', ['my.map.a': 2, 'my.map.c': 2] as Map<String, Object>, 2),
                        PropertySource.of('high', ['my.map[some_key]': 3, 'my.map[a]': 3] as Map<String, Object>, 3))
                .start()
        def metadata = new MutableAnnotationMetadata()
        metadata.addDeclaredAnnotation(MapFormat.name, [keyFormat: StringConvention.RAW])
        def raw = Argument.of(Map, 'map', metadata, Argument.of(String, 'K'), Argument.of(Integer, 'V'))

        expect: 'the same from the catalog of generated and of raw keys'
        context.getProperty('my.map', Argument.mapOf(String, Integer)).get() == [a: 3, c: 2, 'some-key': 3]
        context.getProperty('my.map', raw).get() == [a: 3, c: 2, some_key: 3]

        cleanup:
        context.close()
    }

    void "test an element of a list written with #first and then with #second"() {
        given:
        ApplicationContext context = ApplicationContext.builder()
                .propertySources(
                        PropertySource.of('low', ['my.map': [a: [1]]] as Map<String, Object>, 1),
                        PropertySource.of('middle', [(first): 2] as Map<String, Object>, 2),
                        PropertySource.of('high', [(second): 3] as Map<String, Object>, 3))
                .start()

        expect:
        context.getProperty('my.map', Argument.mapOf(String, Integer)).get() == [a: 3, 'a[0]': 3]

        cleanup:
        context.close()

        where:
        first          | second
        'my.map.a[0]'  | 'my.map[a][0]'
        'my.map[a][0]' | 'my.map.a[0]'
    }

    void "test the brackets in a key of a map are not an index"() {
        given:
        ApplicationContext context = ApplicationContext.run(configuration)

        expect:
        context.getProperty('my.map', Argument.mapOf(String, String)).get() == ['section.a[b]': 'v']

        cleanup:
        context.close()

        where:
        configuration << [
                ['my.map.section': ['a[b]': 'v']],
                ['my.map': [section: ['a[b]': 'v']]]
        ]
    }

    void "test a map found under its normalized name"() {
        given:
        ApplicationContext context = ApplicationContext.builder()
                .propertySources(
                        PropertySource.of('low', ['my.map': [port: 1]] as Map<String, Object>, 1),
                        PropertySource.of('high', ['my.map.port': 2] as Map<String, Object>, 2))
                .start()

        expect: 'the same when read again'
        ['my-map', 'my.map', 'my-map'].every {
            context.getProperty(it, Argument.mapOf(String, Integer)).get() == [port: 2]
        }

        cleanup:
        context.close()
    }

    void "test a placeholder that stands for a map replaces the map of a lower source"() {
        given:
        ApplicationContext context = ApplicationContext.builder()
                .propertySources(
                        PropertySource.of('low', low as Map<String, Object>, 1),
                        PropertySource.of('high', [defaults: [port: 9090]] + high as Map<String, Object>, 2))
                .start()

        expect:
        context.getProperty('my.map', Argument.mapOf(String, Integer)).get() == ['server.port': 9090]

        cleanup:
        context.close()

        where:
        low                                  | high
        ['my.map': [server: [port: 8080]]]   | ['my.map': [server: '${defaults}']]
        ['my.map.server': [port: 8080]]      | ['my.map.server': '${defaults}']
        ['my.map.server.port': 8080]         | ['my.map.server': '${defaults}']
    }

    void "test the default key format"() {
        given:
        ApplicationContext context = ApplicationContext.run(configuration as Map<String, Object>)

        expect:
        context.getProperty('my.map', Argument.mapOf(String, String)).get() == expected

        cleanup:
        context.close()

        where:
        configuration                              || expected
        ['my.map.nested.some_key': 'a']            || ['nested.some-key': 'a']
        ['my.map.nested': [some_key: 'a']]         || ['nested.some_key': 'a']
        ['my.map': [nested: [some_key: 'a']]]      || ['nested.some_key': 'a']
    }

    void "test a map that holds a placeholder for itself does not expand forever"() {
        given:
        ApplicationContext context = ApplicationContext.run([
                'defaults'     : [port: 8080, self: '${defaults}'],
                'my.map.server': '${defaults}'
        ] as Map<String, Object>)

        expect:
        context.getProperty('my.map', Argument.mapOf(String, Integer)).get() == ['server.port': 8080]

        cleanup:
        context.close()
    }

    void "test a random value is the same in the map and in a lookup of the property"() {
        given:
        ApplicationContext context = ApplicationContext.run(configuration as Map<String, Object>)
        def lookup = { context.getProperty('my.map', Argument.mapOf(String, String)).get().values().first() }

        when:
        String first = lookup()

        then:
        first ==~ /[0-9a-f-]{36}/
        lookup() == first
        context.getProperty(property, String).get() == first

        cleanup:
        context.close()

        where:
        configuration                                    | property
        ['my.map.id': '${random.uuid}']                  | 'my.map.id'
        ['my.map': [id: '${random.uuid}']]               | 'my.map.id'
        ['my.map.nested': [id: '${random.uuid}']]        | 'my.map.nested.id'
    }

    void "test the keys of a map that is already flat are kept"() {
        given:
        ApplicationContext context = ApplicationContext.run(['my.map': [(TimeUnit.SECONDS): 'a', (TimeUnit.DAYS): 'b']])

        expect:
        context.getProperty('my.map', Argument.mapOf(TimeUnit, String)).get() == [(TimeUnit.SECONDS): 'a', (TimeUnit.DAYS): 'b']

        cleanup:
        context.close()
    }

    void "test a string key does not replace the value of another key with the same text"() {
        given:
        Map<Object, Object> map = [:]
        map.put(1, 'numeric')
        map.put('1', 'text')
        ApplicationContext context = ApplicationContext.run(['my.map': map] as Map<String, Object>)

        when:
        Map<Object, String> result = context.getProperty('my.map', Argument.mapOf(Object, String)).get()

        then:
        result.get(1) == 'numeric'
        result.get('1') == 'text'

        cleanup:
        context.close()
    }

    void "test flat maps have the key format, also with an explicit transformation"() {
        given:
        def context = buildContext('test.Test', """
package test;

import io.micronaut.context.annotation.Property;
import io.micronaut.core.convert.format.MapFormat;
import io.micronaut.core.naming.conventions.StringConvention;
import jakarta.inject.Singleton;
import java.util.Map;

@Singleton
class Test {
    @Property(name = "my.map")
    @MapFormat($transformation keyFormat = StringConvention.RAW)
    public Map<String, String> raw;

    @Property(name = "my.map")
    @MapFormat($transformation keyFormat = StringConvention.CAMEL_CASE)
    public Map<String, String> camelCase;

    @Property(name = "my.map")
    @MapFormat($transformation keyFormat = StringConvention.UNDER_SCORE_SEPARATED)
    public Map<String, String> upperCase;
}
""", false, configuration)
        def bean = getBean(context, 'test.Test')

        expect:
        bean.raw == ['nested.some_key': 'a']
        bean.camelCase == ['nested.someKey': 'a']
        bean.upperCase == [NESTED_SOME_KEY: 'a']

        cleanup:
        context.close()

        where:
        [transformation, configuration] << [
                ['', 'transformation = MapFormat.MapTransformation.FLAT,'],
                [
                        ['my.map.nested.some_key': 'a'],
                        ['my.map.nested': [some_key: 'a']],
                        ['my.map': [nested: [some_key: 'a']]]
                ]
        ].combinations()
    }
}

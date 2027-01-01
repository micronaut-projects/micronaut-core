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
package io.micronaut.inject.configproperties

import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.BeanProperties
import io.micronaut.context.env.ConfigurationKeys
import io.micronaut.context.env.PropertySource
import io.micronaut.context.env.PropertySourcePropertyResolver
import io.micronaut.core.convert.DefaultMutableConversionService
import io.micronaut.core.convert.MutableConversionService
import io.micronaut.core.type.Argument
import io.micronaut.core.util.CollectionUtils
import io.micronaut.core.value.PropertyResolver
import io.micronaut.inject.qualifiers.Qualifiers
import spock.lang.Issue
import spock.lang.Specification
import spock.lang.Unroll

import java.util.function.Function

class ConfigurationPropertiesSpec extends Specification {

    void "test submap with generics binding"() {
        given:
        ApplicationContext ctx = ApplicationContext.run(
                'foo.bar.map.key1.key2.property':10,
                'foo.bar.map.key1.key2.property2.property':10
        )

        expect:
        ctx.getBean(MyConfig).map.containsKey('key1')
        ctx.getBean(MyConfig).map.get("key1") instanceof Map
        ctx.getBean(MyConfig).map.get("key1").get("key2") instanceof MyConfig.Value
        ctx.getBean(MyConfig).map.get("key1").get("key2").property == 10
        ctx.getBean(MyConfig).map.get("key1").get("key2").property2
        ctx.getBean(MyConfig).map.get("key1").get("key2").property2.property == 10
        !ctx.getBeanDefinition(MyConfig).getAnnotation(BeanProperties.class)

        cleanup:
        ctx.close()
    }

    void "test submap with generics binding and conversion"() {
        given:
        ApplicationContext ctx = ApplicationContext.run(
                'foo.bar.map.key1.key2.property':'10',
                'foo.bar.map.key1.key2.property2.property':'10'
        )

        expect:
        ctx.getBean(MyConfig).map.containsKey('key1')
        ctx.getBean(MyConfig).map.get("key1") instanceof Map
        ctx.getBean(MyConfig).map.get("key1").get("key2") instanceof MyConfig.Value
        ctx.getBean(MyConfig).map.get("key1").get("key2").property == 10
        ctx.getBean(MyConfig).map.get("key1").get("key2").property2
        ctx.getBean(MyConfig).map.get("key1").get("key2").property2.property == 10

        cleanup:
        ctx.close()
    }

    void "test configuration properties binding"() {
        given:
        ApplicationContext applicationContext = ApplicationContext.builder("test").build()
        applicationContext.environment.addPropertySource(PropertySource.of(
            'test',
            ['foo.bar.innerVals': [
                    ['expire-unsigned-seconds': 123], ['expireUnsignedSeconds': 600]
            ],
             'foo.bar.port':'8080',
             'foo.bar.max-size':'1MB',
             'foo.bar.another-size':'1MB',
            'foo.bar.anotherPort':'9090',
            'foo.bar.intList':"1,2,3",
            'foo.bar.stringList':"1,2",
            'foo.bar.flags.one':'1',
            'foo.bar.flags.two':'2',
            'foo.bar.urlList':"http://test.com, http://test2.com",
            'foo.bar.urlList2':["http://test.com", "http://test2.com"],
            'foo.bar.url':'http://test.com']
        ))

        applicationContext.start()

        MyConfig config = applicationContext.getBean(MyConfig)

        expect:
        config.innerVals.size() == 2
        config.innerVals[0].expireUnsignedSeconds == 123
        config.innerVals[1].expireUnsignedSeconds == 600
        config.port == 8080
        config.maxSize == 1048576
        config.anotherSize == 1048576
        config.anotherPort == 9090
        config.intList == [1,2,3]
        config.flags == [one:1, two:2]
        config.urlList == [new URL('http://test.com'),new URL('http://test2.com')]
        config.urlList2 == [new URL('http://test.com'),new URL('http://test2.com')]
        config.stringList == ["1", "2"]
        config.emptyList == null
        config.url.get() == new URL('http://test.com')
        !config.anotherUrl.isPresent()
        config.defaultPort == 9999
        config.defaultValue == 9999
        config.primitiveDefaultValue == 9999
    }

    @Unroll
    void "test configuration properties list binding accepts every spelling of an indexed key inner segment #key"() {
        given: "the same indexed key written with a differently cased or separated inner segment"
        ApplicationContext applicationContext = ApplicationContext.builder("test").build()
        applicationContext.environment.addPropertySource(PropertySource.of(
            'test',
            [(key): 123]
        ))
        applicationContext.start()

        expect: "every spelling binds to the same property of the object in the List"
        applicationContext.getBean(MyConfig).innerVals[0].expireUnsignedSeconds == 123

        cleanup:
        applicationContext.close()

        where:
        key << [
            'foo.bar.innerVals[0].expireUnsignedSeconds',
            'foo.bar.innerVals[0].expire-unsigned-seconds',
            'foo.bar.innerVals[0].expire_unsigned_seconds',
            'foo.bar.innerVals[0].EXPIRE_UNSIGNED_SECONDS',
        ]
    }

    void "test configuration inner class properties binding"() {
        given:
        ApplicationContext applicationContext = ApplicationContext.builder("test").build()
        applicationContext.environment.addPropertySource(PropertySource.of(
            'foo.bar.inner.enabled':'true',
        ))

        applicationContext.start()

        MyConfig config = applicationContext.getBean(MyConfig)

        expect:
        config.inner.enabled
    }

    void "test binding to a map field"() {
        ApplicationContext context = ApplicationContext.run(CollectionUtils.mapOf("map.field.yyy.zzz", 3, "map.field.yyy.xxx", 2, "map.field.yyy.yyy", 3))
        MapProperties config = context.getBean(MapProperties.class)

        expect:
        config.field.containsKey('yyy')

        cleanup:
        context.close()
    }

    void "test binding to a map setter"() {
        ApplicationContext context = ApplicationContext.run(CollectionUtils.mapOf("map.setter.yyy.zzz", 3, "map.setter.yyy.xxx", 2, "map.setter.yyy.yyy", 3))
        MapProperties config = context.getBean(MapProperties.class)

        expect:
        config.setter.containsKey('yyy')

        cleanup:
        context.close()
    }

    void "test camelCase vs kebab_case"() {
        ApplicationContext context1 = ApplicationContext.run("rec1")
        ApplicationContext context2 = ApplicationContext.run("rec2")

        RecConf config1 = context1.getBean(RecConf.class)
        RecConf config2 = context2.getBean(RecConf.class)

        expect:
            config1 == config2

        cleanup:
            context1.close()
            context2.close()
    }

    void "test optional configuration"() {
        ApplicationContext context = ApplicationContext.run([
                "config.optional.str": "tst",
                "config.optional.dbl": "123.123",
                "config.optional.itgr": "456",
                "config.optional.lng": "334455",
        ])
        OptionalProperties config = context.getBean(OptionalProperties.class)

        expect:
            config.getStr().get() == "tst"
            config.getDbl().asDouble == 123.123 as double
            config.getItgr().asInt == 456
            config.getLng().asLong == 334455

        cleanup:
            context.close()
    }

    @Issue("https://github.com/micronaut-projects/micronaut-core/issues/10215")
    void "test configuration properties binding of the number in #key"() {
        given:
        ApplicationContext context = ApplicationContext.run([('configuration-example.' + key): 3])

        expect:
        context.getBean(DigitsConfigurationExample)[property] == 3

        cleanup:
        context.close()

        where:
        key                    | property
        'foo123Bar'            | 'foo123Bar'
        'foo123-bar'           | 'foo123Bar'
        'foo-123-bar'          | 'foo123Bar'
        'snake_case1234_prop'  | 'snakeCase1234Prop'
        'snake_case_1234_prop' | 'snakeCase1234Prop'
        'kebab-case1234-prop'  | 'kebabCase1234Prop'
        'kebab-case-1234-prop' | 'kebabCase1234Prop'
        'oauth2-client1'       | 'oauth2Client1'
        'oauth2-client-1'      | 'oauth2Client1'
        'oauth-2-client1'      | 'oauth2Client1'
        'oauth-2-client-1'     | 'oauth2Client1'
    }

    void "test a key that matches the property name wins over one with a separated number"() {
        given:
        ApplicationContext context = ApplicationContext.run(properties)

        expect:
        context.getBean(DigitsConfigurationExample).foo123Bar == 2

        cleanup:
        context.close()

        where:
        properties << [
                ['configuration-example.foo-123-bar': 1, 'configuration-example.foo123-bar': 2],
                ['configuration-example.foo123-bar': 2, 'configuration-example.foo-123-bar': 1],
        ]
    }

    void "test a separated number in the key of a list and of an interface"() {
        given:
        ApplicationContext context = ApplicationContext.run([
                'configuration-example.values-1[0]': 'a',
                'configuration-example.values-1[1]': 'b',
                'configuration-interface.foo-123-bar': 3,
                'configuration-record[0].map-1.child': 'x',
                'configuration-record[0].hosts1[0]': 'a',
                'configuration-record[0].hosts-1': 'b',
                'configuration-record[0].endpoint-1.host': 'localhost',
                'configuration-example.optional-map-1.child': 'x',
        ])
        context.getBean(MutableConversionService).addConverter(Map, DigitsConfigurationRecord.Endpoint, { Map map ->
            new DigitsConfigurationRecord.Endpoint(map.host as String)
        } as Function)

        expect:
        context.getBean(DigitsConfigurationExample).values1 == ['a', 'b']
        context.getBean(DigitsConfigurationInterface).foo123Bar == 3
        context.getBean(DigitsConfigurationRecord).map1().get() == [child: 'x']
        context.getBean(DigitsConfigurationRecord).hosts1() == ['a'] as String[]
        context.getBean(DigitsConfigurationRecord).endpoint1().host() == 'localhost'
        context.getBean(DigitsConfigurationExample).optionalMap1.get() == [child: 'x']

        cleanup:
        context.close()
    }

    void "test the key of a single value is not hidden by keys below the other form"() {
        given:
        ApplicationContext context = ApplicationContext.run([
                'configuration-example.foo123-bar.child': 1,
                'configuration-example.foo-123-bar': 3,
                'configuration-example.map1.child': 'x',
                'configuration-example.map-1': 'y',
                'configuration-record[0].endpoint1.host': 'primary',
                'configuration-record[0].endpoint-1': new DigitsConfigurationRecord.Endpoint('secondary'),
        ])
        context.getBean(MutableConversionService).addConverter(Map, DigitsConfigurationRecord.Endpoint, { Map map ->
            new DigitsConfigurationRecord.Endpoint(map.host as String)
        } as Function)

        expect:
        context.getBean(DigitsConfigurationExample).foo123Bar == 3
        context.getBean(DigitsConfigurationExample).map1 == [child: 'x']
        context.getBean(DigitsConfigurationRecord).endpoint1().host() == 'primary'

        cleanup:
        context.close()
    }

    void "test keys below the property name only hide an object with a separated number if it can be converted from a map"() {
        given: 'a conversion service without the converters of the JSON support'
        def conversionService = new DefaultMutableConversionService()
        def resolver = new PropertySourcePropertyResolver(conversionService, false)
        resolver.addPropertySource(PropertySource.of([
                'configuration.endpoint1.host': 'primary',
                'configuration.endpoint-1': new DigitsConfigurationRecord.Endpoint('secondary'),
        ]))
        def argument = Argument.of(DigitsConfigurationRecord.Endpoint)

        expect:
        ConfigurationKeys.resolve(resolver, conversionService, 'configuration.endpoint1', argument) == 'configuration.endpoint-1'

        when:
        conversionService.addConverter(Map, DigitsConfigurationRecord.Endpoint, { Map map ->
            new DigitsConfigurationRecord.Endpoint(map.host as String)
        } as Function)

        then:
        ConfigurationKeys.resolve(resolver, conversionService, 'configuration.endpoint1', argument) == 'configuration.endpoint1'
    }

    void "test a separated number in the key of a property resolver"() {
        given:
        def conversionService = new DefaultMutableConversionService()
        def resolver = new PropertySourcePropertyResolver(conversionService, false)
        resolver.addPropertySource(PropertySource.of(['configuration.settings-1.host': 'localhost']))
        def argument = Argument.of(PropertyResolver)

        when:
        def key = ConfigurationKeys.resolve(resolver, conversionService, 'configuration.settings1', argument)

        then:
        resolver.getProperty(key, argument).get().getProperty('host', String).get() == 'localhost'
    }

    void "test the number of the command line option #option is not separated"() {
        given:
        ApplicationContext context = ApplicationContext.run([(option): 3])

        expect:
        context.getBean(DigitsConfigurationExample).foo123Bar == value

        cleanup:
        context.close()

        where:
        option           | value
        'app-foo123Bar'  | 3
        'app-foo-123Bar' | 0
    }

    void "test a separated number of an EachProperty bean whose name looks like a wildcard"() {
        given:
        ApplicationContext context = ApplicationContext.run([
                'digit-clients.*-blue.port-1': 3,
                'digit-clients.*-blue.port': 4,
        ])

        expect:
        context.getBean(DigitsClient, Qualifiers.byName('*-blue')).port1 == 3
        context.getBean(DigitsClient, Qualifiers.byName('*-blue')).port == 4

        cleanup:
        context.close()
    }

    void "test a separated number is only found for configuration beans"() {
        given:
        ApplicationContext context = ApplicationContext.run([
                'configuration-example.foo-123-bar': '${configuration-example.foo123-bar:5}',
        ])

        expect: 'the placeholder refers to the other form, which is not configured'
        context.getBean(DigitsConfigurationExample).foo123Bar == 5
        !context.containsProperty('configuration-example.foo123-bar')
        !context.getProperty('configuration-example.foo123-bar', Integer).present

        cleanup:
        context.close()
    }
}

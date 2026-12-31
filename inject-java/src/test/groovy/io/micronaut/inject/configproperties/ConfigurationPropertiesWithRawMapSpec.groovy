package io.micronaut.inject.configproperties

import io.micronaut.annotation.processing.test.AbstractTypeElementSpec
import io.micronaut.context.ApplicationContext
import spock.lang.Issue

class ConfigurationPropertiesWithRawMapSpec extends AbstractTypeElementSpec {

    void 'test that injected raw properties are correct'() {
        given:
        ApplicationContext context = ApplicationContext.run(
                'jpa.properties.hibernate.fooBar':'good',
                'jpa.properties.hibernate.CAP':'whatever'
        )

        expect:"when using StringConvention.RAW the map is injected as is"
        context.getBean(MyHibernateConfig)
                .properties == ['hibernate.fooBar':'good', 'hibernate.CAP': 'whatever']

        and:"When not using StringConvention.RAW then you get the normalized versions"
        context.getBean(MyHibernateConfig2)
                .properties == ['hibernate.foo-bar':'good', 'hibernate.cap': 'whatever']
    }

    @Issue("https://github.com/micronaut-projects/micronaut-core/issues/9699")
    void 'test that a raw map of an @EachProperty bean is injected when its name is written as #name'() {
        given:
        ApplicationContext context = buildContext('test.SomeProperty', """
package test;

import io.micronaut.context.annotation.EachProperty;
import io.micronaut.core.convert.format.MapFormat;
import io.micronaut.core.naming.conventions.StringConvention;
import java.util.Map;

@EachProperty("some-property")
public class SomeProperty {
    private String stringValue;
    private Map<String, Map<String, Double>> mapValue;

    public String getStringValue() {
        return stringValue;
    }

    public void setStringValue(String stringValue) {
        this.stringValue = stringValue;
    }

    public Map<String, Map<String, Double>> getMapValue() {
        return mapValue;
    }

    public void setMapValue(@MapFormat(keyFormat = StringConvention.RAW) Map<String, Map<String, Double>> mapValue) {
        this.mapValue = mapValue;
    }
}
""", false, [
                ('some-property.' + name + '.string-value')                  : 'text',
                ('some-property.' + name + '.map-value.Raw_Data.Foo')        : 4,
                ('some-property.' + name + '.map-value.Raw_Data.Foo_under')  : 2
        ])

        when:
        def bean = context.getBean(context.classLoader.loadClass('test.SomeProperty'))

        then:
        bean.stringValue == 'text'
        bean.mapValue == [Raw_Data: [Foo: 4, Foo_under: 2]]

        cleanup:
        context.close()

        where:
        name << ['working', 'working-kebab-case', 'with_underscore', 'withCamelCase']
    }

    @Issue("https://github.com/micronaut-projects/micronaut-core/issues/7290")
    void 'test that a raw flat map is injected when its property is in camel case'() {
        given:
        ApplicationContext context = buildContext('test.FooConfig', """
package test;

import io.micronaut.context.annotation.ConfigurationInject;
import io.micronaut.context.annotation.ConfigurationProperties;
import io.micronaut.core.convert.format.MapFormat;
import io.micronaut.core.naming.conventions.StringConvention;
import java.util.Map;

@ConfigurationProperties("foo.config")
public class FooConfig {
    private final String fooBar;
    private final Map<String, String> barBlah;

    @ConfigurationInject
    public FooConfig(String fooBar,
                     @MapFormat(transformation = MapFormat.MapTransformation.FLAT, keyFormat = StringConvention.RAW) Map<String, String> barBlah) {
        this.fooBar = fooBar;
        this.barBlah = barBlah;
    }

    public String getFooBar() {
        return fooBar;
    }

    public Map<String, String> getBarBlah() {
        return barBlah;
    }
}
""", false, [
                'foo.config.barBlah.a.b.c-d'     : 'value1',
                'foo.config.barBlah.e.f.g-h'     : 'value2',
                'foo.config.barBlah.e.fooBarBlah': 'value3',
                'foo.config.fooBar'              : 'something'
        ])

        when:
        def bean = context.getBean(context.classLoader.loadClass('test.FooConfig'))

        then:
        bean.fooBar == 'something'
        bean.barBlah == ['a.b.c-d': 'value1', 'e.f.g-h': 'value2', 'e.fooBarBlah': 'value3']

        cleanup:
        context.close()
    }
}

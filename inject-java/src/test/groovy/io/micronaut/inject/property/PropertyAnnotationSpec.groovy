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
package io.micronaut.inject.property

import io.micronaut.annotation.processing.test.AbstractTypeElementSpec
import io.micronaut.context.ApplicationContext
import spock.lang.Issue

class PropertyAnnotationSpec extends AbstractTypeElementSpec {

    void "test inject with property"() {
        given:
        def context = buildContext('''
package injectwithcontext;

import io.micronaut.context.annotation.Property;
import jakarta.inject.Inject;

class Test {
    @Inject
    @Property(name="foo", defaultValue = "10")
    public int value;
}
''')
        expect:
        getBean(context, 'injectwithcontext.Test').value == 10

        cleanup:
        context.close()
    }

    void "test a map bound with a property keeps the entries the configuration holds without a value"() {
        given:
        Map<String, Object> properties = new LinkedHashMap<>()
        properties.put('my.nulls.present', 'one')
        properties.put('my.nulls.absent', null)
        def context = buildContext('injectnulls.Test', '''
package injectnulls;

import io.micronaut.context.annotation.Property;
import io.micronaut.core.convert.format.MapFormat;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import org.jspecify.annotations.Nullable;
import java.util.Map;

@Singleton
class Test {
    @Inject
    @Property(name = "my.nulls")
    @MapFormat(transformation = MapFormat.MapTransformation.FLAT)
    public Map<String, @Nullable Object> objects;

    @Inject
    @Property(name = "my.nulls")
    @MapFormat(transformation = MapFormat.MapTransformation.FLAT)
    public Map<String, Object> nonNullableObjects;

    @Inject
    @Property(name = "my.nulls")
    @MapFormat(transformation = MapFormat.MapTransformation.FLAT)
    public Map<String, String> strings;
}
''', false, properties)
        def bean = getBean(context, 'injectnulls.Test')

        expect:
        context.getProperties('my.nulls').containsKey('absent')
        bean.objects.containsKey('absent')
        bean.objects.get('absent') == null
        bean.objects.get('present') == 'one'
        bean.nonNullableObjects == [present: 'one']
        // a String converts from nothing: the entry without a value is left out
        bean.strings == [present: 'one']

        cleanup:
        context.close()
    }

    @Issue('https://github.com/micronaut-projects/micronaut-core/issues/8800')
    void "test the injected sub map of the guide"() {
        given:
        def context = buildContext('submap.Test', '''
package submap;

import io.micronaut.context.annotation.Property;
import io.micronaut.core.convert.format.MapFormat;
import io.micronaut.core.naming.conventions.StringConvention;
import jakarta.inject.Singleton;
import java.util.Map;
import java.util.Properties;

@Singleton
class Test {
    @Property(name = "jpa.default.properties")
    @MapFormat(transformation = MapFormat.MapTransformation.FLAT, keyFormat = StringConvention.RAW)
    public Map<String, String> flatRaw;

    @Property(name = "jpa.default.properties")
    @MapFormat(transformation = MapFormat.MapTransformation.FLAT)
    public Map<String, String> flat;

    @Property(name = "jpa.default.properties")
    public Map<String, Object> nested;

    @Property(name = "jpa.default.properties")
    @MapFormat(keyFormat = StringConvention.RAW)
    public Properties jpaProperties;
}
''', false, [
                'jpa.default.properties.hibernate.hbm2ddl.auto': 'update',
                'jpa.default.properties.hibernate.show_sql'    : true
        ])
        def bean = getBean(context, 'submap.Test')

        expect:
        bean.flatRaw == ['hibernate.hbm2ddl.auto': 'update', 'hibernate.show_sql': 'true']
        bean.flat == ['hibernate.hbm2ddl.auto': 'update', 'hibernate.show-sql': 'true']
        bean.nested == [hibernate: [hbm2ddl: [auto: 'update'], 'show-sql': true]]
        bean.jpaProperties == ['hibernate.hbm2ddl.auto': 'update', 'hibernate.show_sql': 'true']

        cleanup:
        context.close()
    }

    void "test inject properties"() {
        given:
        ApplicationContext ctx = ApplicationContext.run(
                'spec.name': getClass().simpleName,
                'my.string':'foo',
                'my.int':10,
                'my.map.one':'one',
                'my.map.one.two':'two',

                'my.multi-value-map.one[0]':'one',
                'my.multi-value-map.one[1]':'two',
                'my.multi-value-map.one[2]':'three',
                'my.multi-value-map.one': ['one', 'two', 'three'],
                'my.multi-value-map.two[0]':'two',
                'my.multi-value-map.two': ['two'],
        )

        ConstructorPropertyInject constructorInjectedBean = ctx.getBean(ConstructorPropertyInject)
        MethodPropertyInject methodInjectedBean = ctx.getBean(MethodPropertyInject)
        FieldPropertyInject fieldInjectedBean = ctx.getBean(FieldPropertyInject)

        expect:
        constructorInjectedBean.nullable == null
        constructorInjectedBean.integer == 10
        constructorInjectedBean.str == 'foo'
        constructorInjectedBean.values == ['one':'one', 'one.two':'two']
        methodInjectedBean.nullable == null
        methodInjectedBean.integer == 10
        methodInjectedBean.str == 'foo'
        methodInjectedBean.values == ['one':'one', 'one.two':'two']
        fieldInjectedBean.nullable == null
        fieldInjectedBean.integer == 10
        fieldInjectedBean.str == 'foo'
        fieldInjectedBean.values == ['one':'one', 'one.two':'two']
        fieldInjectedBean.multiMap == ['one':['one', 'two', 'three'], 'two':['two']]
        fieldInjectedBean.defaultInject == ['one':'one']
    }

    void "test a class with only a property annotation is a bean and injected"() {
        given:
        ApplicationContext ctx = ApplicationContext.run(
                'my.int':10,
        )

        expect:
        ctx.getBean(PropertyOnlyInject).integer == 10
    }
}

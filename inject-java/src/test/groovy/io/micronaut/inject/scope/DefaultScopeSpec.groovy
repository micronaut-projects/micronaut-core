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
package io.micronaut.inject.scope

import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Prototype
import io.micronaut.annotation.processing.test.AbstractTypeElementSpec
import io.micronaut.core.annotation.AnnotationUtil
import io.micronaut.inject.BeanDefinition
import io.micronaut.inject.writer.BeanDefinitionWriter
import jakarta.inject.Singleton
import spock.lang.Issue

/**
 * @author graemerocher
 * @since 1.0
 */
class DefaultScopeSpec extends AbstractTypeElementSpec {

    void "test default scope no override"() {
        given:"A bean that defines no explicit scope"
        when:
        BeanDefinition beanDefinition = buildBeanDefinition('test.MyBean', '''
package test;

import io.micronaut.inject.scope.*;

@SomeAnn
class MyBean {
}


''')
        then:"the default scope is singleton"
        beanDefinition.hasDeclaredStereotype(Singleton)
        beanDefinition.isSingleton()
    }

    void "test default scope with override"() {
        given:"A bean that defines no explicit scope"
        when:
        BeanDefinition beanDefinition = buildBeanDefinition('test.MyBean', '''
package test;

import io.micronaut.inject.scope.*;
import io.micronaut.context.annotation.*;

@SomeAnn
@Prototype
class MyBean {
}


''')
        then:"the default scope is singleton"
        !beanDefinition.hasDeclaredStereotype(AnnotationUtil.SINGLETON)
        beanDefinition.hasDeclaredStereotype(Prototype)
        !beanDefinition.isSingleton()
    }

    void "test default scope override factory"() {
        given:"A bean factory that overrides the default scope"
        BeanDefinition beanDefinition = buildBeanDefinition('test.MyBeanFactory','''
package test;

import io.micronaut.inject.scope.*;

@io.micronaut.context.annotation.Factory
@io.micronaut.context.annotation.Prototype
class MyBeanFactory {
    @SomeAnn
    @io.micronaut.context.annotation.Prototype
    MyBean myBean() {
        return new MyBean();
    } 
}

class MyBean {
}
''')

        expect:"the default scope is singleton"
        !beanDefinition.isSingleton()
        beanDefinition.scopeName.get() == Prototype.NAME
    }


    void "test default scope override factory bean"() {
        given:"A bean that defines no explicit scope"
        when:
        ClassLoader classLoader = buildClassLoader('test.MyBean', '''
package test;

import io.micronaut.inject.scope.*;

@io.micronaut.context.annotation.Factory
class MyBeanFactory {
    @SomeAnn
    @io.micronaut.context.annotation.Prototype
    MyBean myBean() {
        return new MyBean();
    } 
}

class MyBean {
}
''')
        BeanDefinition beanDefinition = classLoader
                .loadClass('test.$MyBeanFactory$MyBean0' + BeanDefinitionWriter.CLASS_SUFFIX)
                .newInstance()

        then:"the default scope is singleton"
        !beanDefinition.hasDeclaredStereotype(Singleton)
        !beanDefinition.isSingleton()
    }

    void "test default scope for @Bean annotation"() {
        given:"A bean that defines no explicit scope"
        when:
        ClassLoader classLoader = buildClassLoader('test.MyBean', '''
package test;

import io.micronaut.inject.scope.*;

@io.micronaut.context.annotation.Factory
class MyBeanFactory {
    @io.micronaut.context.annotation.Bean
    MyBean myBean() {
        return new MyBean();
    } 
}

class MyBean {
}
''')
        BeanDefinition beanDefinition = classLoader
                .loadClass('test.$MyBeanFactory$MyBean0' + BeanDefinitionWriter.CLASS_SUFFIX)
                .newInstance()

        then:"the default scope is singleton"
        !beanDefinition.hasDeclaredStereotype(Singleton)
        !beanDefinition.isSingleton()
    }

    @Issue("https://github.com/micronaut-projects/micronaut-core/issues/8058")
    void "test @Bean has no scope on a class, factory method or factory field"() {
        given:
        ApplicationContext context = buildContext('''
package test;

import io.micronaut.context.annotation.Bean;
import io.micronaut.context.annotation.Factory;

@Bean
class OnClass {
}

class FromMethod {
}

class FromField {
}

@Factory
class MyBeanFactory {
    @Bean
    FromField field = new FromField();

    @Bean
    FromMethod method() {
        return new FromMethod();
    }
}
''')

        expect: "the beans have no scope, although the factory is a singleton"
        ['OnClass', 'FromMethod', 'FromField'].every {
            BeanDefinition definition = getBeanDefinition(context, "test.$it")
            !definition.singleton && definition.scopeName.empty
        }
        getBeanDefinition(context, 'test.MyBeanFactory').singleton

        and: "the class and the method give a new instance each time"
        !getBean(context, 'test.OnClass').is(getBean(context, 'test.OnClass'))
        !getBean(context, 'test.FromMethod').is(getBean(context, 'test.FromMethod'))

        when: "the field of the singleton factory is assigned another object"
        def original = getBean(context, 'test.FromField')
        def factory = getBean(context, 'test.MyBeanFactory')
        def replacement = original.class.getDeclaredConstructor().tap { accessible = true }.newInstance()
        factory.class.getDeclaredField('field').tap { accessible = true }.set(factory, replacement)

        then: "the field is read on each lookup"
        !original.is(replacement)
        getBean(context, 'test.FromField').is(replacement)

        cleanup:
        context.close()
    }

    @Issue("https://github.com/micronaut-projects/micronaut-core/issues/8058")
    void "test a factory method with #annotations returning a @Singleton type has scope #scope"() {
        given:
        ApplicationContext context = buildContext("""
package test;

import io.micronaut.context.annotation.Bean;
import io.micronaut.context.annotation.Factory;
import io.micronaut.context.annotation.Prototype;
import jakarta.inject.Named;
import jakarta.inject.Singleton;

interface Engine {
}

@Singleton
class V8Engine implements Engine {
}

@Factory
class EngineFactory {
    $annotations
    $returnType engine() {
        return new V8Engine();
    }
}
""")
        Class<?> type = context.classLoader.loadClass("test.$returnType")
        BeanDefinition definition = context.getBeanDefinitions(type).find {
            it.declaringType.get().simpleName == 'EngineFactory'
        }

        expect:
        definition.scopeName.orElse(null) == scope
        definition.singleton == (scope == AnnotationUtil.SINGLETON)
        context.getBean(definition).is(context.getBean(definition)) == definition.singleton

        cleanup:
        context.close()

        where:
        annotations             | returnType || scope
        '@Bean'                 | 'V8Engine' || AnnotationUtil.SINGLETON
        '@Bean'                 | 'Engine'   || null
        '@Bean @Named("v8")'    | 'V8Engine' || null
        '@Prototype'            | 'V8Engine' || Prototype.NAME
        '@Singleton'            | 'Engine'   || AnnotationUtil.SINGLETON
    }
}

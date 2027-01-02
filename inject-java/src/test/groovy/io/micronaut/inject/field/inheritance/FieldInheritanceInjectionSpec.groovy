package io.micronaut.inject.field.inheritance

import io.micronaut.context.ApplicationContext
import io.micronaut.annotation.processing.test.AbstractTypeElementSpec
import io.micronaut.inject.writer.BeanDefinitionWriter

class FieldInheritanceInjectionSpec extends AbstractTypeElementSpec {

    void "test injecting into super abstract class"() {
        when:
        ApplicationContext context = buildContext('test.Listener', '''
package test;

import jakarta.inject.Singleton;
import jakarta.inject.Inject;

abstract class AbstractListener  {
@Inject protected SomeBean someBean;
}

@Singleton
class SomeBean {
}

@Singleton
class Listener extends AbstractListener {
}
''')

        then:
        noExceptionThrown()

        when:
        context.classLoader.loadClass('test.$AbstractListener' + BeanDefinitionWriter.CLASS_SUFFIX)

        then:
        thrown(ClassNotFoundException)

        when:
        Class<?> clazz = context.classLoader.loadClass('test.Listener')
        Object bean = context.getBean(clazz)

        then:
        noExceptionThrown()
        bean.someBean != null
    }

    void "test a subclass is not a bean just because it inherits injected members"() {
        given:
        ApplicationContext context = buildContext('''
package test;

import io.micronaut.context.annotation.Prototype;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;

@Singleton
class SomeBean {
}

abstract class AbstractCommand {
    @Inject SomeBean field;
    SomeBean parameter;

    @Inject
    void setParameter(SomeBean parameter) {
        this.parameter = parameter;
    }
}

class PlainCommand extends AbstractCommand {
}

@Prototype
class ScopedCommand extends AbstractCommand {
}

class InjectingCommand extends AbstractCommand {
    @Inject SomeBean own;
}
''')

        when:
        def scoped = getBean(context, 'test.ScopedCommand')
        def injecting = getBean(context, 'test.InjectingCommand')

        then: "a subclass that is a bean itself gets the inherited members injected"
        [scoped.field, scoped.parameter].every { it != null }
        [injecting.field, injecting.parameter, injecting.own].every { it != null }

        and: "a subclass that declares nothing is not a bean"
        !context.containsBean(context.classLoader.loadClass('test.PlainCommand'))

        cleanup:
        context.close()
    }
}

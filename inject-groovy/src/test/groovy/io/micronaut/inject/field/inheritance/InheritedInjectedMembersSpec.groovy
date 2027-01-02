package io.micronaut.inject.field.inheritance

import io.micronaut.ast.transform.test.AbstractBeanDefinitionSpec
import io.micronaut.context.ApplicationContext

class InheritedInjectedMembersSpec extends AbstractBeanDefinitionSpec {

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

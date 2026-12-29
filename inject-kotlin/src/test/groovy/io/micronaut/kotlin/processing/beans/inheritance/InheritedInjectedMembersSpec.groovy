package io.micronaut.kotlin.processing.beans.inheritance

import io.micronaut.annotation.processing.test.AbstractKotlinCompilerSpec
import io.micronaut.context.ApplicationContext

class InheritedInjectedMembersSpec extends AbstractKotlinCompilerSpec {

    void "test a subclass is not a bean just because it inherits injected members"() {
        given:
        ApplicationContext context = buildContext('''
package test

import io.micronaut.context.annotation.Prototype
import jakarta.inject.Inject
import jakarta.inject.Singleton

@Singleton
class SomeBean

abstract class AbstractCommand {
    @Inject lateinit var field: SomeBean
    var parameter: SomeBean? = null

    @Inject
    fun injectParameter(parameter: SomeBean) {
        this.parameter = parameter
    }
}

class PlainCommand : AbstractCommand()

@Prototype
class ScopedCommand : AbstractCommand()

class InjectingCommand : AbstractCommand() {
    @Inject lateinit var own: SomeBean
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

package io.micronaut.inject.configproperties

import io.micronaut.ast.transform.test.AbstractBeanDefinitionSpec
import org.codehaus.groovy.control.MultipleCompilationErrorsException

class RefreshableConfigurationSpec extends AbstractBeanDefinitionSpec {

    private static final String IMPORTS = '''
package test

import io.micronaut.context.annotation.*
import io.micronaut.runtime.context.scope.Refreshable

'''

    void "@Refreshable is rejected on a mutable configuration class"() {
        when:
        buildBeanDefinition('test.Config', IMPORTS + '@Refreshable @ConfigurationProperties("c") class Config { String color }')

        then:
        def e = thrown(MultipleCompilationErrorsException)
        e.message.contains('@Refreshable cannot be used on the mutable configuration class [test.Config]')
    }

    void "@Refreshable compiles on configuration bound through the constructor"() {
        expect:
        buildBeanDefinition('test.Config', IMPORTS + '''
@Refreshable @ConfigurationProperties("c") class Config { final String color; @ConfigurationInject Config(String color) { this.color = color } }
''')
    }
}

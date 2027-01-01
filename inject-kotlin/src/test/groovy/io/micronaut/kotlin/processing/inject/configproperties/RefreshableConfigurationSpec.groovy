package io.micronaut.kotlin.processing.inject.configproperties

import spock.lang.Specification

import static io.micronaut.annotation.processing.test.KotlinCompiler.buildBeanDefinition

class RefreshableConfigurationSpec extends Specification {

    private static final String IMPORTS = '''
package test

import io.micronaut.context.annotation.*
import io.micronaut.runtime.context.scope.Refreshable

'''

    void "@Refreshable is rejected on a mutable configuration class"() {
        when:
        buildBeanDefinition('test.Config', IMPORTS + '@Refreshable @ConfigurationProperties("c") class Config { var color: String? = null }')

        then:
        def e = thrown(RuntimeException)
        e.message.contains('@Refreshable cannot be used on the mutable configuration class [test.Config]')
    }

    void "@Refreshable compiles on configuration bound through the constructor: #source"() {
        expect:
        buildBeanDefinition('test.Config', IMPORTS + source)

        where:
        source << [
            '@Refreshable @ConfigurationProperties("c") data class Config(val color: String)',
            '@Refreshable @ConfigurationProperties("c") data class Config(var color: String)',
            '@Refreshable @ConfigurationProperties("c") class Config @ConfigurationInject constructor(val color: String)'
        ]
    }
}

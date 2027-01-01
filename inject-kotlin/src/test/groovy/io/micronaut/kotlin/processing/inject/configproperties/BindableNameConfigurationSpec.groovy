package io.micronaut.kotlin.processing.inject.configproperties

import spock.lang.Specification

import static io.micronaut.annotation.processing.test.KotlinCompiler.buildContext
import static io.micronaut.annotation.processing.test.KotlinCompiler.getBean

class BindableNameConfigurationSpec extends Specification {

    void "the @Bindable name is the configuration key of #kind"() {
        given:
        def context = buildContext('''
package test

import io.micronaut.context.annotation.*
import io.micronaut.core.bind.annotation.Bindable

''' + source, true, ['test.targets': '1,2,3', 'test.t': '10', 'test.size': 5])

        when:
        def config = getBean(context, 'test.Config')

        then:
        config.targets == [10]
        config.size == 5

        cleanup:
        context.close()

        where:
        kind << ['constructor parameters', 'a data class', 'properties', 'setters', 'interface functions', 'interface properties']
        source << ['''
@ConfigurationProperties("test")
class Config @ConfigurationInject constructor(@Bindable("t") val targets: List<Int>, val size: Int)
''', '''
@ConfigurationProperties("test")
data class Config(@Bindable("t") val targets: List<Int>, val size: Int)
''', '''
@ConfigurationProperties("test")
class Config {
    @Bindable("t")
    var targets: List<Int> = listOf()
    var size: Int = 0
}
''', '''
@ConfigurationProperties("test")
class Config {
    @set:Bindable("t")
    var targets: List<Int> = listOf()
    var size: Int = 0
}
''', '''
@ConfigurationProperties("test")
interface Config {
    @Bindable("t")
    fun getTargets(): List<Int>
    fun getSize(): Int
}
''', '''
@ConfigurationProperties("test")
interface Config {
    @get:Bindable("t")
    val targets: List<Int>
    val size: Int
}
''']
    }
}

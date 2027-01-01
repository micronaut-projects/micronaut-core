package io.micronaut.inject.configproperties

import io.micronaut.ast.transform.test.AbstractBeanDefinitionSpec

class BindableNameConfigurationSpec extends AbstractBeanDefinitionSpec {

    void "the @Bindable name is the configuration key of #kind"() {
        given:
        def context = buildContext('''
package test

import io.micronaut.context.annotation.*
import io.micronaut.core.bind.annotation.Bindable

''' + source, true, ['test.targets': '1,2,3', 'test.t': '10', 'test.size': 5])

        when:
        def config = context.getBean(context.classLoader.loadClass('test.Config'))

        then:
        config.targets == [10]
        config.size == 5

        cleanup:
        context.close()

        where:
        kind << ['constructor parameters', 'properties', 'setters', 'interface methods']
        source << ['''
@ConfigurationProperties("test")
class Config {
    final List<Integer> targets
    final int size
    @ConfigurationInject
    Config(@Bindable("t") List<Integer> targets, int size) {
        this.targets = targets
        this.size = size
    }
}
''', '''
@ConfigurationProperties("test")
class Config {
    @Bindable("t") List<Integer> targets
    int size
}
''', '''
@ConfigurationProperties("test")
class Config {
    private List<Integer> targets
    int size
    List<Integer> getTargets() { targets }
    @Bindable("t") void setTargets(List<Integer> targets) { this.targets = targets }
}
''', '''
@ConfigurationProperties("test")
interface Config {
    @Bindable("t") List<Integer> getTargets()
    int getSize()
}
''']
    }
}

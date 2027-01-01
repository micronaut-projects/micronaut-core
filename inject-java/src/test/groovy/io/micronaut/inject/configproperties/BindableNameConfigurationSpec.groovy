package io.micronaut.inject.configproperties

import groovy.json.JsonSlurper
import io.micronaut.annotation.processing.test.AbstractTypeElementSpec
import io.micronaut.context.exceptions.DependencyInjectionException

class BindableNameConfigurationSpec extends AbstractTypeElementSpec {

    private static final Map<String, Object> CONFIG = [
        'test.targets': '1,2,3', 'test.t': '10', 'test.pool-name': 'wrong', 'test.the-pool': 'main', 'test.size': 5
    ]

    void "the @Bindable name is the configuration key of #kind"() {
        given:
        def context = buildContext('test.Config', IMPORTS + source, true, CONFIG)

        when:
        def config = getBean(context, 'test.Config')

        then:
        config.targets == [10]
        config.poolName == 'main'
        config.size == 5

        cleanup:
        context.close()

        where:
        kind << ['constructor parameters', 'record components', 'components of a record with an explicit constructor',
                 'setters', 'setter parameters', 'fields with a setter', 'getters with a setter', 'accessible fields', 'interface methods']
        source << ['''
@ConfigurationProperties("test")
class Config {
    private final List<Integer> targets;
    private final String poolName;
    private final int size;
    @ConfigurationInject
    Config(@Bindable("t") List<Integer> targets, @Bindable("thePool") String poolName, int size) {
        this.targets = targets;
        this.poolName = poolName;
        this.size = size;
    }
    public List<Integer> getTargets() { return targets; }
    public String getPoolName() { return poolName; }
    public int getSize() { return size; }
}
''', '''
@ConfigurationProperties("test")
record Config(@Bindable("t") List<Integer> targets, @Bindable("thePool") String poolName, int size) {
    public List<Integer> getTargets() { return targets; }
    public String getPoolName() { return poolName; }
    public int getSize() { return size; }
}
''', '''
@ConfigurationProperties("test")
record Config(@Bindable("t") List<Integer> targets, @Bindable("thePool") String poolName, int size) {
    Config(List<Integer> targets, String poolName, int size) {
        this.targets = targets;
        this.poolName = poolName;
        this.size = size;
    }
    public List<Integer> getTargets() { return targets; }
    public String getPoolName() { return poolName; }
    public int getSize() { return size; }
}
''', bean('', '@Bindable("%s")', '', ''), bean('', '', '@Bindable("%s")', ''),
    bean('@Bindable("%s")', '', '', ''), bean('', '', '', '@Bindable("%s")'), '''
@ConfigurationProperties("test")
class Config {
    @Bindable("t") protected List<Integer> targets;
    @Bindable("thePool") protected String poolName;
    protected int size;
    public List<Integer> getTargets() { return targets; }
    public String getPoolName() { return poolName; }
    public int getSize() { return size; }
}
''', '''
@ConfigurationProperties("test")
interface Config {
    @Bindable("t") List<Integer> getTargets();
    @Bindable("thePool") String getPoolName();
    int getSize();
}
''']
    }

    void "a @Bindable name applies under the prefix of an each property and next to a default value"() {
        given:
        def context = buildContext('test.Config', IMPORTS + '''
@EachProperty("test")
record Config(@Parameter String name, @Bindable("t") int targets, @Bindable(value = "s", defaultValue = "7") int size) {
}
''', true, ['test.one.t': 1, 'test.one.targets': 2, 'test.one.size': 3, 'test.two.t': 4, 'test.two.s': 5])
        def type = context.classLoader.loadClass('test.Config')

        expect:
        context.getBeansOfType(type).collect { [it.name(), it.targets(), it.size()] } as Set == [['one', 1, 7], ['two', 4, 5]] as Set

        cleanup:
        context.close()
    }

    void "the plain name is not read when there is a @Bindable name"() {
        given:
        def context = buildContext('test.Config', IMPORTS + '''
@ConfigurationProperties("test")
record Config(@Bindable("t") String targets) {
}
''', true, ['test.targets': 'x'])

        when:
        getBean(context, 'test.Config')

        then:
        def e = thrown(DependencyInjectionException)
        e.message.contains('test.t')

        cleanup:
        context.close()
    }

    void "the configuration metadata has the @Bindable names"() {
        given:
        String source = IMPORTS + '''
@ConfigurationProperties("test")
record Config(
    @Bindable("size") @jakarta.validation.constraints.NotNull List<Integer> targets,
    @Bindable("max.size") @jakarta.validation.constraints.NotNull @jakarta.validation.constraints.Min(3) Integer size) {
}
'''

        when:
        def metadata = new JsonSlurper().parseText(buildAndReadResourceAsString('META-INF/spring-configuration-metadata.json', source))
        def schema = new JsonSlurper().parseText(buildAndReadResourceAsString('META-INF/micronaut-configuration-schemas/test.Config.json', source))

        then:
        metadata.get('properties')*.name as Set == ['test.size', 'test.max.size'] as Set
        schema.get('properties').keySet() == ['size', 'max'] as Set
        schema.required as Set == ['size', 'max'] as Set
        schema.get('properties').size.type == 'array'
        schema.get('properties').size.items.type == 'integer'
        schema.get('properties').max.required == ['size']
        schema.get('properties').max.get('properties').size.type == 'integer'
        schema.get('properties').max.get('properties').size.minimum == 3
    }

    void "the schema does not use a property of the class that only has the name of the key"() {
        given:
        String source = IMPORTS + '''
@ConfigurationProperties("test")
class Config {
    @ConfigurationInject
    Config(@Bindable("port") int value, @Bindable("port") int other) {
    }
    @jakarta.validation.constraints.NotNull
    @jakarta.validation.constraints.Min(1024)
    public Integer getPort() { return 8080; }
}
'''

        when:
        def schema = new JsonSlurper().parseText(buildAndReadResourceAsString('META-INF/micronaut-configuration-schemas/test.Config.json', source))

        then:
        schema.get('properties').port.type == 'integer'
        schema.get('properties').port.minimum == null
        !schema.get('properties').port.containsKey('allOf')
        schema.required == null
    }

    void "the schema of a key has the constraints of every property that is bound to it"() {
        given:
        String source = IMPORTS + '''
@ConfigurationProperties("test")
record Config(@Bindable("port") int primary, @Bindable("port") @jakarta.validation.constraints.Min(1024) int secondary) {
}
'''

        when:
        def metadata = new JsonSlurper().parseText(buildAndReadResourceAsString('META-INF/spring-configuration-metadata.json', source))
        def schema = new JsonSlurper().parseText(buildAndReadResourceAsString('META-INF/micronaut-configuration-schemas/test.Config.json', source))

        then:
        metadata.get('properties')*.name == ['test.port']
        schema.get('properties').port.type == 'integer'
        schema.get('properties').port.allOf == [[minimum: 1024]]
    }

    void "parameters of several methods with the same name can have different @Bindable names"() {
        given:
        String source = IMPORTS + '''
@ConfigurationProperties("test")
class Config {
    public String first;
    public String second;
    public String third;
    @ConfigurationInject
    void first(@Bindable("a") String value) { this.first = value; }
    @ConfigurationInject
    void second(@Bindable("b") String value) { this.second = value; }
    @ConfigurationInject
    void third(@Bindable("b") String value) { this.third = value; }
}
'''
        def context = buildContext('test.Config', source, true, ['test.a': 'one', 'test.b': 'two'])

        when:
        def config = getBean(context, 'test.Config')
        def metadata = new JsonSlurper().parseText(buildAndReadResourceAsString('META-INF/spring-configuration-metadata.json', source))

        then:
        config.first == 'one'
        config.second == 'two'
        config.third == 'two'
        metadata.get('properties')*.name.count('test.a') == 1
        metadata.get('properties')*.name.count('test.b') == 1

        cleanup:
        context.close()
    }

    void "the command line option of #kind has the @Bindable name"() {
        given:
        def context = buildContext('test.Config', IMPORTS + source, true, ['app-t': '10', 'app-targets': '20'])

        expect:
        getBean(context, 'test.Config').targets == 10

        cleanup:
        context.close()

        where:
        kind << ['a field', 'a constructor parameter', 'a record with an explicit constructor']
        source << ['''
@ConfigurationProperties(value = "test", cliPrefix = "app-")
class Config {
    @Bindable("t") protected int targets;
    public int getTargets() { return targets; }
}
''', '''
@ConfigurationProperties(value = "test", cliPrefix = "app-")
class Config {
    private final int targets;
    @ConfigurationInject
    Config(@Bindable("t") int targets) { this.targets = targets; }
    public int getTargets() { return targets; }
}
''', '''
@ConfigurationProperties(value = "test", cliPrefix = "app-")
record Config(@Bindable("t") int targets) {
    Config(int targets) { this.targets = targets; }
    public int getTargets() { return targets; }
}
''']
    }

    private static final String IMPORTS = '''
package test;

import io.micronaut.context.annotation.*;
import io.micronaut.core.bind.annotation.Bindable;
import java.util.List;
'''

    private static String bean(String field, String setter, String parameter, String getter) {
        def on = { String annotation, String name -> annotation.replace('%s', name) }
        """
@ConfigurationProperties("test")
class Config {
    ${on(field, 't')} private List<Integer> targets;
    ${on(field, 'thePool')} private String poolName;
    private int size;
    ${on(getter, 't')} public List<Integer> getTargets() { return targets; }
    ${on(setter, 't')} public void setTargets(${on(parameter, 't')} List<Integer> targets) { this.targets = targets; }
    ${on(getter, 'thePool')} public String getPoolName() { return poolName; }
    ${on(setter, 'thePool')} public void setPoolName(${on(parameter, 'thePool')} String poolName) { this.poolName = poolName; }
    public int getSize() { return size; }
    public void setSize(int size) { this.size = size; }
}
"""
    }
}

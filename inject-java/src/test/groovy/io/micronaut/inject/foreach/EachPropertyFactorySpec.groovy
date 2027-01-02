package io.micronaut.inject.foreach

import io.micronaut.annotation.processing.test.AbstractTypeElementSpec
import io.micronaut.context.ApplicationContext
import io.micronaut.inject.qualifiers.Qualifiers
import spock.lang.Issue

@Issue("https://github.com/micronaut-projects/micronaut-core/issues/9796")
class EachPropertyFactorySpec extends AbstractTypeElementSpec {

    private static final String TYPES = '''
import io.micronaut.context.annotation.*;
import jakarta.inject.*;

@EachProperty("target")
class Target {
    private final String name;
    private String value = "default";
    Target(@Parameter String name) { this.name = name; }
    public String getName() { return name; }
    public String getValue() { return value; }
    public void setValue(String value) { this.value = value; }
}

@EachProperty("source")
class Source {
    private final String name;
    Source(@Parameter String name) { this.name = name; }
    public String getName() { return name; }
}
'''

    private ApplicationContext context(Map<String, Object> config, String factoryMember) {
        buildContext('test.TargetFactory', "package test;\n" + TYPES + """
@Factory
class TargetFactory {
    $factoryMember
}
""", true, config)
    }

    private static final String EACH_BEAN_METHOD =
        '@EachBean(Source.class) Target target(Source source) { Target t = new Target("factory-" + source.getName()); t.setValue("made"); return t; }'

    void "test @EachBean factory of an @EachProperty type without matching configuration"() {
        given:
        def context = context(['source.one.x': '1', 'source.two.x': '2'], EACH_BEAN_METHOD)
        def type = context.classLoader.loadClass('test.Target')

        expect:
        context.getBeansOfType(type)*.name.sort() == ['factory-one', 'factory-two']
        context.getBean(type, Qualifiers.byName("one")).value == 'made'

        cleanup:
        context.close()
    }

    void "test @EachBean factory of an @EachProperty type with other matching configuration"() {
        given:
        def context = context(['source.one.x': '1', 'target.two.value': 'configured'], EACH_BEAN_METHOD)
        def type = context.classLoader.loadClass('test.Target')

        expect:
        context.getBeansOfType(type)*.name.sort() == ['factory-one', 'two']
        context.getBean(type, Qualifiers.byName("one")).value == 'made'
        context.getBean(type, Qualifiers.byName("two")).value == 'configured'

        cleanup:
        context.close()
    }

    void "test @EachBean factory that replaces an @EachProperty type"() {
        given:
        def context = context(['source.one.x': '1', 'target.one.value': 'configured', 'target.two.value': 'configured'], '@Replaces(Target.class) ' + EACH_BEAN_METHOD)
        def type = context.classLoader.loadClass('test.Target')

        expect:
        context.getBeansOfType(type)*.name == ['factory-one']
        context.getBean(type).value == 'made'

        cleanup:
        context.close()
    }

    void "test @Singleton factory of an @EachProperty type is created for each configuration entry"() {
        given:
        def context = context(['target.one.value': 'configured'], '@Singleton @Replaces(Target.class) Target target(@Parameter String name) { return new Target("factory-" + name); }')
        def type = context.classLoader.loadClass('test.Target')

        expect:
        context.getBeansOfType(type)*.name == ['factory-one']
        context.getBean(type, Qualifiers.byName("one")).value == 'configured'

        cleanup:
        context.close()
    }
}

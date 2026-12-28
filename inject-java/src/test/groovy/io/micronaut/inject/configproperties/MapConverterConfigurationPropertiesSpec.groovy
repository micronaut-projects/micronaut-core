package io.micronaut.inject.configproperties

import io.micronaut.annotation.processing.test.AbstractTypeElementSpec
import io.micronaut.context.ApplicationContext
import io.micronaut.context.env.PropertySource
import spock.lang.Issue

@Issue("https://github.com/micronaut-projects/micronaut-core/issues/8214")
class MapConverterConfigurationPropertiesSpec extends AbstractTypeElementSpec {

    private static final String TYPES = '''
package test;

import io.micronaut.context.annotation.*;
import io.micronaut.core.convert.*;
import jakarta.inject.Singleton;
import java.util.*;

class Model {
    final String name;
    Model(String name) { this.name = name; }
    @Override public String toString() { return name; }
}

class Unconverted {
    private String name;
    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
}

@Singleton
class ModelConverter implements TypeConverter<Map<String, String>, Model> {
    @Override
    public Optional<Model> convert(Map<String, String> map, Class<Model> targetType, ConversionContext context) {
        return Optional.ofNullable(map.get("key1")).map(Model::new);
    }
}

// the JSON modules register a converter of any map to any object
@Singleton
class AnyConverter implements TypeConverter<Map, Object> {
    @Override
    public Optional<Object> convert(Map map, Class<Object> targetType, ConversionContext context) {
        throw new IllegalStateException("Unexpected conversion to " + targetType);
    }
}
'''

    private ApplicationContext contextFor(String source, Map<String, Object> properties) {
        ApplicationContext context = buildContext('test.MyConfig', TYPES + source, true)
        context.environment.addPropertySource(PropertySource.of('test', properties))
        context
    }

    void "test a converter from Map is used for the sub-properties of a #kind"() {
        given:
        ApplicationContext context = contextFor("""
@ConfigurationProperties("app.main")
class MyConfig {
    $member
    Object value() { return myModel; }
}
""", ['app.main.my-model.key1': 'one', 'app.main.my-model.key2': 'two'])

        expect:
        getBean(context, 'test.MyConfig').value().toString() == expected

        cleanup:
        context.close()

        where:
        kind              | expected        | member
        'setter'          | 'one'           | 'private Model myModel; public void setMyModel(Model m) { myModel = m; } public Model getMyModel() { return myModel; }'
        'field'           | 'one'           | 'protected Model myModel;'
        'optional setter' | 'Optional[one]' | 'private Optional<Model> myModel = Optional.empty(); public void setMyModel(Optional<Model> m) { myModel = m; } public Optional<Model> getMyModel() { return myModel; }'
    }

    void "test a converter from Map is used for each property"() {
        given:
        ApplicationContext context = contextFor('''
@EachProperty("app.items")
class MyConfig {
    private Model model = new Model("default");
    public void setModel(Model m) { model = m; }
    public Model getModel() { return model; }
}
''', ['app.items.a.model.key1': 'one', 'app.items.b.other': 'x'])

        expect:
        context.getBeansOfType(context.classLoader.loadClass('test.MyConfig'))*.model*.toString() as Set == ['one', 'default'] as Set

        cleanup:
        context.close()
    }

    void "test defaults are kept for #properties"() {
        given:
        ApplicationContext context = contextFor('''
@ConfigurationProperties("app.main")
class MyConfig {
    private Model model = new Model("default");
    private Unconverted other = new Unconverted();
    private String text = "text";
    private java.time.Duration time = java.time.Duration.ZERO;
    public void setModel(Model m) { model = m; }
    public Model getModel() { return model; }
    public void setOther(Unconverted o) { other = o; }
    public Unconverted getOther() { return other; }
    public void setText(String t) { text = t; }
    public String getText() { return text; }
    public void setTime(java.time.Duration t) { time = t; }
    public java.time.Duration getTime() { return time; }
}
''', properties)
        def config = getBean(context, 'test.MyConfig')

        expect:
        config.model.toString() == 'default'
        config.other != null
        config.other.name == null
        config.text == 'text'
        config.time == java.time.Duration.ZERO

        cleanup:
        context.close()

        where:
        properties << [
            [:],
            ['app.main.modelling.key1': 'one'],
            ['app.main.other.name': 'x', 'app.main.text.a': 'x', 'app.main.time.a': 'x']
        ]
    }
}

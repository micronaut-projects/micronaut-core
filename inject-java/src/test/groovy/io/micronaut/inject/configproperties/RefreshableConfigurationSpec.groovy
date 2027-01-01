package io.micronaut.inject.configproperties

import io.micronaut.annotation.processing.test.AbstractTypeElementSpec

import javax.tools.Diagnostic

class RefreshableConfigurationSpec extends AbstractTypeElementSpec {

    private static final String WARNING = '@Refreshable has no benefit on the configuration bean [test.Config]'
    private static final String IMPORTS = '''
package test;

import io.micronaut.context.annotation.*;
import io.micronaut.runtime.context.scope.Refreshable;
import jakarta.inject.*;

'''

    void "@Refreshable is rejected on a mutable configuration class: #description"() {
        when:
        buildBeanDefinition('test.Config', IMPORTS + source)

        then:
        def e = thrown(RuntimeException)
        e.message.contains('@Refreshable cannot be used on the mutable configuration class [test.Config]')

        where:
        description      | source
        'setter'         | '@Refreshable @ConfigurationProperties("c") class Config { private String color; public String getColor() { return color; } public void setColor(String c) { color = c; } }'
        'field'          | '@Refreshable @ConfigurationProperties("c") class Config { protected String color; }'
        '@Property'      | '@Refreshable @ConfigurationProperties("c") class Config { @Property(name = "c.color") String color; }'
        'builder'        | '@Refreshable @ConfigurationProperties("c") class Config { @ConfigurationBuilder(prefixes = "with") final Target target = new Target(); } class Target { public void withColor(String c) { } }'
        'inject method'  | '@Refreshable @ConfigurationProperties("c") class Config { @ConfigurationInject void bind(String color) { } }'
        'bound @Inject'  | '@Refreshable @ConfigurationProperties("c") class Config { @Inject void bind(@Property(name = "c.color") String color) { } }'
        '@EachProperty'  | '@Refreshable @EachProperty("c") class Config { private String color; public String getColor() { return color; } public void setColor(String c) { color = c; } }'
        'inherited'      | '@Refreshable @ConfigurationProperties("c") class Config extends Base { } class Base { private String color; public String getColor() { return color; } public void setColor(String c) { color = c; } }'
        'meta-annotated' | '@Live @ConfigurationProperties("c") class Config { private String color; public void setColor(String c) { color = c; } } @Refreshable @java.lang.annotation.Retention(java.lang.annotation.RetentionPolicy.RUNTIME) @interface Live { }'
    }

    void "@Refreshable gives a warning on a configuration bean that is not updated in place: #description"() {
        expect:
        warnings(source).count { it.contains(WARNING) } == 1

        where:
        description                | source
        'interface'                | '@Refreshable @ConfigurationProperties("c") interface Config { String getColor(); }'
        'record'                   | '@Refreshable @ConfigurationProperties("c") record Config(String color) { }'
        'constructor'              | '@Refreshable @ConfigurationProperties("c") class Config { @ConfigurationInject Config(String color) { } }'
        'constructor with setter'  | '@Refreshable @ConfigurationProperties("c") class Config { private String color; @ConfigurationInject Config(String color) { this.color = color; } public String getColor() { return color; } public void setColor(String c) { color = c; } }'
        '@EachProperty record'     | '@Refreshable @EachProperty("c") record Config(@Parameter String name, String color) { }'
        'nothing bound'            | '@Refreshable @ConfigurationProperties("c") class Config { @Inject jakarta.inject.Provider<String> bean; }'
        'method injects a bean'    | '@Refreshable @ConfigurationProperties("c") class Config { @ConfigurationInject void bind(Service service) { } } @Singleton class Service { }'
        'builder without methods'  | '@Refreshable @ConfigurationProperties("c") class Config { @ConfigurationBuilder(prefixes = "with") final Target target = new Target(); } class Target { public void setColor(String c) { } }'
        'abstract'                 | '@Refreshable @ConfigurationProperties("c") abstract class Config { private String color; public String getColor() { return color; } public void setColor(String c) { color = c; } }'
    }

    void "@Refreshable is accepted without a warning: #description"() {
        expect:
        !warnings(source).any { it.contains('@Refreshable') }

        where:
        description                     | source
        'no annotation'                 | '@ConfigurationProperties("c") class Config { private String color; public String getColor() { return color; } public void setColor(String c) { color = c; } }'
        'the class extends one with it' | '@ConfigurationProperties("c") class Config extends Base { private String color; public String getColor() { return color; } public void setColor(String c) { color = c; } } @Refreshable class Base { }'
        'the class only injects one'    | '@Refreshable class Config { @Inject Other other; } @ConfigurationProperties("c") class Other { private String color; public String getColor() { return color; } public void setColor(String c) { color = c; } }'
        'another configuration reader'  | '@Refreshable @Reader("c") class Config { private String color; public String getColor() { return color; } public void setColor(String c) { color = c; } } @ConfigurationReader(prefix = "c") @java.lang.annotation.Retention(java.lang.annotation.RetentionPolicy.RUNTIME) @interface Reader { String value(); }'
    }

    private List<String> warnings(String source) {
        try (def parser = newJavaParser()) {
            parser.generate('test.Config', IMPORTS + source)
            return parser.diagnosticCollector.diagnostics
                .findAll { it.kind in [Diagnostic.Kind.WARNING, Diagnostic.Kind.MANDATORY_WARNING] }
                .collect { it.getMessage(Locale.ENGLISH) }
        }
    }
}

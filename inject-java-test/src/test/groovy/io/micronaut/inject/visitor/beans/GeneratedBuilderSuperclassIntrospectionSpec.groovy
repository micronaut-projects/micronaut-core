package io.micronaut.inject.visitor.beans

import io.micronaut.annotation.processing.test.AbstractTypeElementSpec
import io.micronaut.annotation.processing.test.JavaParser
import io.micronaut.core.beans.BeanIntrospection
import org.jspecify.annotations.NonNull
import spock.lang.Issue

import javax.annotation.processing.AbstractProcessor
import javax.annotation.processing.Processor
import javax.annotation.processing.RoundEnvironment
import javax.lang.model.SourceVersion
import javax.lang.model.element.Element
import javax.lang.model.element.TypeElement

/**
 * An interface whose nested builder extends a builder that another annotation processor generates in the same
 * compilation, together with the implementation of the interface, as Immutables does.
 */
class GeneratedBuilderSuperclassIntrospectionSpec extends AbstractTypeElementSpec {

    @Issue("https://github.com/micronaut-projects/micronaut-core/issues/8329")
    void "an introspected type with a nested builder that extends a generated builder compiles"() {
        when:
        BeanIntrospection introspection = buildBeanIntrospection('test.Discovery', source('@Introspected'))

        then:
        introspection.beanType.name == 'test.Discovery'
        introspection.propertyNames as List == ['title']
    }

    void "a builder that returns the generated implementation is introspected when set with #member"() {
        when:
        BeanIntrospection introspection = buildBeanIntrospection('test.Discovery',
            source("@Introspected(builder = @Introspected.IntrospectionBuilder($member))"))

        then:
        introspection.hasBuilder()

        when:
        BeanIntrospection builderIntrospection = introspection.class.classLoader
            .loadClass('test.$Discovery$Builder$Introspection').getDeclaredConstructor().newInstance()

        then:
        builderIntrospection.beanMethods*.name as Set == ['title', 'build'] as Set
        builderIntrospection.beanMethods.find { it.name == 'build' }.returnType.type.name == 'test.DiscoveryImpl'

        where:
        member << [
            'builderClass = Discovery.Builder.class',
            'builderMethod = "builder"',
            'builderClass = Discovery.Builder.class, creatorMethod = "build"'
        ]
    }

    void "a builder that builds an unrelated type is still rejected"() {
        when:
        buildBeanIntrospection('test.Thing', '''
package test;

import io.micronaut.core.annotation.Introspected;

@Introspected(builder = @Introspected.IntrospectionBuilder(builderClass = Thing.Builder.class))
public interface Thing {
    String getTitle();

    class Builder {
        public Builder title(String title) {
            return this;
        }

        public String build() {
            return "";
        }
    }
}
''')

        then:
        def e = thrown(RuntimeException)
        e.message.contains('No build method found in builder: test.Thing$Builder')
    }

    private static String source(String introspected) {
        """
package test;

import io.micronaut.core.annotation.Introspected;

$introspected
@GenerateImplementation
public interface Discovery {
    String getTitle();

    static Builder builder() {
        return new Builder();
    }

    class Builder extends DiscoveryImpl.Builder {
    }
}

@interface GenerateImplementation {}
"""
    }

    @Override
    protected JavaParser newJavaParser() {
        return new JavaParser() {
            @Override
            protected @NonNull List<Processor> getAnnotationProcessors() {
                return [new ImplementationGeneratingProcessor()] + super.getAnnotationProcessors()
            }
        }
    }

    /**
     * Generates {@code <Name>Impl} with a nested builder for each type annotated {@code test.GenerateImplementation}.
     */
    static class ImplementationGeneratingProcessor extends AbstractProcessor {

        @Override
        Set<String> getSupportedAnnotationTypes() {
            return ['test.GenerateImplementation'] as Set
        }

        @Override
        SourceVersion getSupportedSourceVersion() {
            return SourceVersion.latestSupported()
        }

        @Override
        boolean process(Set<? extends TypeElement> annotations, RoundEnvironment roundEnv) {
            for (TypeElement annotation : annotations) {
                for (Element element : roundEnv.getElementsAnnotatedWith(annotation)) {
                    String name = element.simpleName.toString()
                    processingEnv.filer.createSourceFile("test.${name}Impl", element).openWriter().withWriter { writer ->
                        writer << """package test;

public final class ${name}Impl implements ${name} {
    private final String title;

    private ${name}Impl(String title) {
        this.title = title;
    }

    @Override
    public String getTitle() {
        return title;
    }

    public static class Builder {
        private String title;

        public Builder() {
            if (!(this instanceof ${name}.Builder)) {
                throw new UnsupportedOperationException("Use: new ${name}.Builder()");
            }
        }

        public final ${name}.Builder title(String title) {
            this.title = title;
            return (${name}.Builder) this;
        }

        public ${name}Impl build() {
            return new ${name}Impl(title);
        }
    }
}
"""
                    }
                }
            }
            return false
        }
    }
}

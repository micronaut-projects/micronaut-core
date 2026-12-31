package io.micronaut.inject.visitor.beans

import io.micronaut.annotation.processing.test.AbstractTypeElementSpec
import io.micronaut.annotation.processing.test.JavaParser
import io.micronaut.context.ApplicationContext
import org.jspecify.annotations.NonNull
import spock.lang.Issue

import javax.annotation.processing.AbstractProcessor
import javax.annotation.processing.Processor
import javax.annotation.processing.RoundEnvironment
import javax.lang.model.SourceVersion
import javax.lang.model.element.TypeElement

/**
 * A type that another annotation processor generates in the same compilation does not exist in the round its users
 * are first seen. Bean definitions that use it in their generics must be written once it does: written earlier, they
 * refer to the classes {@code <any>} or {@code Generated$Generated} and cannot be loaded.
 */
@Issue("https://github.com/micronaut-projects/micronaut-core/issues/7976")
class GeneratedTypeArgumentSpec extends AbstractTypeElementSpec {

    private boolean generateFirst

    void "a bean whose type variable is bounded by a generated type is injected, generating processor first: #first"() {
        given:
        generateFirst = first

        when:
        ApplicationContext context = buildContext('''
package test;

import jakarta.inject.Inject;
import jakarta.inject.Singleton;

@Singleton
class Bounded<T extends Generated> {
}

@Singleton
class BoundedByNested<T extends Generated.Nested<?, ?>> {
}

interface Action<B extends Generated.Nested<?, ?>> {
}

@Singleton
class ActionImpl implements Action<Generated.Nested<?, ?>> {
}

@Singleton
class User {
    @Inject Bounded<?> bounded;
    @Inject BoundedByNested<?> boundedByNested;
    @Inject Action<?> action;
}
''')
        def user = getBean(context, 'test.User')
        def definition = context.getBeanDefinition(context.classLoader.loadClass('test.Bounded'))
        def nestedDefinition = context.getBeanDefinition(context.classLoader.loadClass('test.BoundedByNested'))
        def action = context.getBeanDefinition(user.class).injectedFields.find { it.name == 'action' }

        then:
        user.bounded
        user.boundedByNested
        user.action
        definition.typeArguments*.type*.name == ['test.Generated']
        nestedDefinition.typeArguments*.type*.name == ['test.Generated$Nested']
        action.asArgument().typeParameters*.type*.name == ['test.Generated$Nested']

        cleanup:
        context?.close()

        where:
        first << [true, false]
    }

    @Override
    protected JavaParser newJavaParser() {
        return new JavaParser() {
            @Override
            protected @NonNull List<Processor> getAnnotationProcessors() {
                List<Processor> processors = super.getAnnotationProcessors()
                return generateFirst ? [new GeneratingProcessor()] + processors : processors + [new GeneratingProcessor()]
            }
        }
    }

    static class GeneratingProcessor extends AbstractProcessor {

        private boolean generated

        @Override
        Set<String> getSupportedAnnotationTypes() {
            return ['*'] as Set
        }

        @Override
        SourceVersion getSupportedSourceVersion() {
            return SourceVersion.latestSupported()
        }

        @Override
        boolean process(Set<? extends TypeElement> annotations, RoundEnvironment roundEnv) {
            if (!generated) {
                generated = true
                processingEnv.filer.createSourceFile('test.Generated').openWriter().withWriter { writer ->
                    writer << '''package test;

public class Generated {
    public static class Nested<A, B extends Nested<A, B>> {
    }
}
'''
                }
            }
            return false
        }
    }
}

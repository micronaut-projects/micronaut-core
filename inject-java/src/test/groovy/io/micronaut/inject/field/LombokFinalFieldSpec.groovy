package io.micronaut.inject.field

import io.micronaut.annotation.processing.test.AbstractTypeElementSpec
import io.micronaut.annotation.processing.test.JavaParser

import javax.annotation.processing.Processor

class LombokFinalFieldSpec extends AbstractTypeElementSpec {

    void "with #annotation on the class, the injected fields for '#field' are #injectedFields"() {
        when:
        def definition = buildBeanDefinition('test.Test', """\
package test;

@jakarta.inject.Singleton
@lombok.AllArgsConstructor
$annotation
class Test {
    @jakarta.inject.Named("first")
    $field
}
""")

        then:
        definition.injectedFields*.name == injectedFields

        where:
        annotation                                                                 | field                                             || injectedFields
        '@lombok.experimental.FieldDefaults(makeFinal = true)'                     | 'Runnable service;'                               || []
        '@lombok.Value'                                                            | 'Runnable service;'                               || []
        '@lombok.experimental.FieldDefaults(makeFinal = true)'                     | '@lombok.experimental.NonFinal Runnable service;' || ['service']
        '@lombok.experimental.FieldDefaults(makeFinal = true)'                     | 'Runnable $service;'                              || ['$service']
        '@lombok.experimental.FieldDefaults(level = lombok.AccessLevel.PROTECTED)' | 'Runnable service;'                               || ['service']
        ''                                                                         | 'Runnable service;'                               || ['service']
    }

    @Override
    protected JavaParser newJavaParser() {
        return new JavaParser() {
            @Override
            protected List<Processor> getAnnotationProcessors() {
                def processors = super.getAnnotationProcessors()
                // Lombok has to run before the Micronaut processors
                ['ClaimingProcessor', 'AnnotationProcessor'].each {
                    processors.add(0, getClass().classLoader.loadClass('lombok.launch.AnnotationProcessorHider$' + it).getDeclaredConstructor().newInstance())
                }
                return processors
            }
        }
    }
}

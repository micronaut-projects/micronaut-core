package io.micronaut.inject.factory

import io.micronaut.annotation.processing.test.AbstractTypeElementSpec

class ConditionalBeanReplacementSpec extends AbstractTypeElementSpec {

    // https://github.com/micronaut-projects/micronaut-core/issues/14267
    void "a factory method can replace a concrete bean disabled by a property requirement"() {
        given:
        def context = buildContext('''
package test.factoryreplacement;

import io.micronaut.context.annotation.Factory;
import io.micronaut.context.annotation.Replaces;
import io.micronaut.context.annotation.Requires;
import jakarta.inject.Singleton;

@Singleton
@Requires(property = "factory-replacement.original.enabled", value = "true")
class GreetingService {
    public String greeting() {
        return "original";
    }
}

@Factory
class GreetingFactory {
    @Singleton
    @Replaces(GreetingService.class)
    GreetingService replacement() {
        return new GreetingService() {
            @Override
            public String greeting() {
                return "replacement";
            }
        };
    }
}
''')

        expect:
        getBean(context, 'test.factoryreplacement.GreetingService').greeting() == 'replacement'

        cleanup:
        context?.close()
    }
}

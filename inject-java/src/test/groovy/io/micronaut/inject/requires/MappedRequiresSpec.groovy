package io.micronaut.inject.requires

import io.micronaut.annotation.processing.test.AbstractTypeElementSpec
import io.micronaut.context.annotation.Requires
import io.micronaut.core.annotation.AnnotationValue
import io.micronaut.inject.annotation.TypedAnnotationMapper
import io.micronaut.inject.visitor.VisitorContext
import spock.lang.Issue

@Issue("https://github.com/micronaut-projects/micronaut-core/issues/12642")
class MappedRequiresSpec extends AbstractTypeElementSpec {

    void "test mapper writing empty members with #annotation and #properties"() {
        given:
        def context = buildContext("test.ClientFactory", """
package test;

import io.micronaut.context.annotation.*;
import io.micronaut.inject.requires.CustomRequires;
import jakarta.inject.Singleton;

@Factory
class ClientFactory {
    @Bean
    @Singleton
    $annotation
    Client client() {
        return new Client();
    }
}

class Client {
}
""", false, properties)

        expect:
        context.containsBean(context.classLoader.loadClass('test.Client')) == enabled

        cleanup:
        context.close()

        where:
        annotation                                              | properties         | enabled
        '@CustomRequires(property = "server")'                  | [server: 'http://a'] | true
        '@CustomRequires(property = "server")'                  | [:]                | false
        '@CustomRequires(property = "server", value = "a")'     | [server: 'a']      | true
        '@CustomRequires(property = "server", value = "a")'     | [server: 'b']      | false
        '@CustomRequires(property = "server", notEquals = "a")' | [server: 'a']      | false
        '@CustomRequires(property = "server", notEquals = "a")' | [server: 'b']      | true
        '@CustomRequires(property = "server", pattern = "a.*")' | [server: 'abc']    | true
        '@CustomRequires(property = "server", pattern = "a.*")' | [server: 'b']      | false
        '@Requires(property = "server", value = "")'            | [server: 'a']      | true
        '@Requires(property = "server", value = "")'            | [:]                | false
        '@Requires(property = "server", notEquals = "")'        | [server: '']       | false
        '@Requires(property = "server", notEquals = "")'        | [server: 'a']      | true
        '@Requires(property = "server", notEquals = "")'        | [:]                | true
    }

    static class CustomRequiresMapper implements TypedAnnotationMapper<CustomRequires> {

        @Override
        Class<CustomRequires> annotationType() {
            return CustomRequires
        }

        @Override
        List<AnnotationValue<?>> map(AnnotationValue<CustomRequires> annotation, VisitorContext visitorContext) {
            def builder = AnnotationValue.builder(Requires)
                .member("beans", annotation.annotationClassValues("beans"))
                .member("property", annotation.stringValue("property").orElse(""))
                .member("value", annotation.stringValue("value").orElse(""))
                .member("defaultValue", annotation.stringValue("defaultValue").orElse(""))
            annotation.stringValue("notEquals").filter { !it.isEmpty() }.ifPresent { builder.member("notEquals", it) }
            annotation.stringValue("pattern").filter { !it.isEmpty() }.ifPresent { builder.member("pattern", it) }
            return [builder.build()]
        }
    }
}

/*
 * Copyright 2017-2026 original authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.micronaut.typescript.annotation.processing.test

import io.micronaut.context.ApplicationContext
import io.micronaut.core.annotation.AnnotationValue
import io.micronaut.core.annotation.Introspected
import io.micronaut.inject.annotation.AnnotationMapper
import io.micronaut.inject.annotation.AnnotationRemapper
import io.micronaut.inject.annotation.AnnotationTransformer
import io.micronaut.inject.annotation.NamedAnnotationMapper
import io.micronaut.inject.annotation.NamedAnnotationTransformer
import io.micronaut.inject.ast.ClassElement
import io.micronaut.inject.ast.MethodElement
import io.micronaut.inject.visitor.TypeElementVisitor
import io.micronaut.inject.visitor.VisitorContext

/**
 * What the harness of the specifications can do, each tried once: TP2 of the plan for coverage parity.
 */
class HarnessSpec extends AbstractTypeScriptTypeElementSpec {

    private Collection<TypeElementVisitor> visitors = []
    private Map<String, AnnotationMapper> mappers = [:]
    private Map<String, AnnotationTransformer> transformers = [:]

    @Override
    protected Collection<TypeElementVisitor> getLocalTypeElementVisitors() {
        return visitors
    }

    @Override
    protected List<AnnotationMapper> getLocalAnnotationMappers(String annotationName) {
        return mappers[annotationName] == null ? [] : [mappers[annotationName]]
    }

    @Override
    protected List<AnnotationTransformer> getLocalAnnotationTransformers(String annotationName) {
        return transformers[annotationName] == null ? [] : [transformers[annotationName]]
    }

    void "a visitor of the specification visits the classes and the methods (H1)"() {
        given:
        visitors = [new TypeElementVisitor<Object, Object>() {
            @Override
            void visitClass(ClassElement element, VisitorContext context) {
                element.annotate(Introspected)
            }

            @Override
            void visitMethod(MethodElement element, VisitorContext context) {
                element.annotate("test.Visited") { it.value(element.name) }
            }
        }]

        expect:
        buildBeanDefinition("test", "Greeter", '''
import { Executable } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";

@Singleton
export class Greeter {
    @Executable
    greet(name: string): string {
        return name;
    }
}
''').with {
            it.hasAnnotation(Introspected) && it.executableMethods[0].stringValue("test.Visited").get() == "greet"
        }
    }

    void "mappers and transformers of the specification (H2)"() {
        given:
        mappers["jakarta.inject.Named"] = new NamedAnnotationMapper() {
            @Override
            String getName() {
                return "jakarta.inject.Named"
            }

            @Override
            List<AnnotationValue<?>> map(AnnotationValue annotation, VisitorContext visitorContext) {
                return [AnnotationValue.builder("test.Mapped").value(annotation.stringValue().get()).build()]
            }
        }
        transformers["io.micronaut.context.annotation.Primary"] = new NamedAnnotationTransformer() {
            @Override
            String getName() {
                return "io.micronaut.context.annotation.Primary"
            }

            @Override
            List<AnnotationValue<?>> transform(AnnotationValue annotation, VisitorContext visitorContext) {
                return [AnnotationValue.builder("test.Transformed").build()]
            }
        }
        def definition = buildBeanDefinition("test", "Shelf", '''
import { Primary } from "java:io.micronaut.context.annotation";
import { Named, Singleton } from "java:jakarta.inject";

@Singleton
@Primary
@Named("books")
export class Shelf {
}
''')

        expect:
        definition.stringValue("test.Mapped").get() == "books"
        definition.hasAnnotation("test.Transformed")
        !definition.hasAnnotation("io.micronaut.context.annotation.Primary")
    }

    void "Java beside the TypeScript (H3)"() {
        given:
        java('''
package beside;

import java.lang.annotation.*;

@Inherited
@Retention(RetentionPolicy.RUNTIME)
public @interface Kept {
    String value() default "";
}
''', '''
package beside;

import jakarta.inject.Singleton;
import java.util.List;

@Singleton
public class Names {
    public List<String> all() {
        return List.of("Ada", "Sam");
    }
}
''', '''
package beside;

public interface Greeting {
    String greet(String name);

    default String twice(String name) {
        return greet(name) + " " + greet(name);
    }
}
''')
        ApplicationContext context = buildContext('''
import { Greeting, Kept, Names } from "java:beside";
import { Singleton } from "java:jakarta.inject";

@Kept("base")
export class Base {
}

@Singleton
export class Polite extends Base implements Greeting.Required {
    constructor(private readonly names: Names) {
        super();
    }

    greet(name: string): string {
        return `Hello ${name} of ${this.names.all().size()}`;
    }
}
''')

        expect:
        getBean(context, "app.Polite").twice("Ada") == "Hello Ada of 2 Hello Ada of 2"
        getBeanDefinition(context, "app.Polite").stringValue("beside.Kept").get() == "base"

        cleanup:
        context.close()
    }

    void "the definitions of intercepted and introduced beans and of what a factory makes (H4)"() {
        given:
        String source = '''
import { Bean, Factory } from "java:io.micronaut.context.annotation";
import { Around, InterceptorBean, Introduction } from "java:io.micronaut.aop";
import type { MethodInterceptor, MethodInvocationContext } from "java:io.micronaut.aop";
import { Singleton } from "java:jakarta.inject";
import { annotation, provided } from "micronaut";

export const Logged = annotation(Around);
export const Made = annotation(Introduction);

@Singleton
@InterceptorBean(Logged)
export class LoggedInterceptor implements MethodInterceptor.Required<any, any> {
    intercept(context: MethodInvocationContext<any, any>): any {
        return context.proceed();
    }
}

@Singleton
@Logged
export class Greeter {
    greet(name: string): string {
        return name;
    }
}

@Singleton
@Made
export abstract class Maker {
    make(): string {
        return provided();
    }
}

export class Engine {
}

@Factory
export class Engines {
    @Bean
    engine(): Engine {
        return new Engine();
    }
}
'''

        expect:
        buildInterceptedBeanDefinition("test", "Greeter", source) != null
        buildIntroducedBeanDefinition("test", "Maker", source) != null
        buildBeanDefinitions("test", source).keySet().any { it.startsWith('$Engines$Engine0') }
    }

    void "the errors of a build, with their positions (H5)"() {
        expect:
        buildErrors("test", '''
import { Singleton } from "java:jakarta.inject";

@Singleton
class Hidden {
}
''').any { it.startsWith("test/source.ts:5: The class [test.Hidden] is a bean") }

        and: "those of the TypeScript compiler"
        buildErrors("test", 'const wrong: string = 1;').any { it.contains("source.ts(1,7): TS2322") }

        and: "and none"
        buildErrors("test", 'export const right: string = "1";') == []
    }

    void "several sources, and a source in no package (H6)"() {
        expect:
        buildBeanDefinition(["a/one.ts": 'export interface One { one(): string; }', "b/two.ts": '''
import { Singleton } from "java:jakarta.inject";
import type { One } from "../a/one";

@Singleton
export class Two implements One {
    one(): string {
        return "two";
    }
}
'''], "b.Two").beanType.interfaces*.name.contains("a.One")
        buildErrors("", '''
import { Singleton } from "java:jakarta.inject";

@Singleton
export class Alone {
}
''').any { it.contains("source.ts:5: Micronaut beans cannot be in the default package") }
        buildClassElement("", "export class Alone {}", "Alone") { it.name } == "Alone"
        buildClassElement(["a/one.ts": 'export class One {}', "b/two.ts": 'import { One } from "../a/one";\nexport class Two extends One {}'], "Two") {
            it.superType.get().name
        } == "a.One"
    }

    void "what a compilation wrote (H7)"() {
        given:
        Map<String, byte[]> output = buildOutput("test", '''
import { ConfigurationProperties } from "java:io.micronaut.context.annotation";

@ConfigurationProperties("engine")
export class EngineConfiguration {
    cylinders = 4;
}
''')

        expect:
        output.containsKey("test/EngineConfiguration.class")
        output.find { it.key.endsWith("spring-configuration-metadata.json") }?.with { new String(it.value).contains("engine.cylinders") }
    }

    void "the introspection of a started context, and options of the processors (H8, H9)"() {
        given:
        processorOptions(["micronaut.processing.group": "example"])
        ApplicationContext context = buildContext('''
import { Introspected } from "java:io.micronaut.core.annotation";

@Introspected
export class Book {
    title = "";
}
''', ["book.title": "Dune"])

        expect:
        getIntrospection(context, "app.Book").propertyNames as List == ["title"]
        context.getRequiredProperty("book.title", String) == "Dune"

        cleanup:
        context.close()
    }

    void "the JDK (H10)"() {
        expect:
        buildBeanDefinition("test", "Clocks", '''
import { Singleton } from "java:jakarta.inject";
import { Duration, Instant } from "java:java.time";
import { Optional, UUID } from "java:java.util";
import { CompletableFuture, TimeUnit } from "java:java.util.concurrent";
import { Supplier } from "java:java.util.function";
import { Stream } from "java:java.util.stream";
import { BigDecimal } from "java:java.math";
import type { JavaFuture } from "micronaut";

@Singleton
export class Clocks implements Supplier<Instant> {
    get(): Instant {
        return Instant.now().plus(Duration.ofSeconds(1));
    }

    unit(price: BigDecimal, id: UUID): Optional<TimeUnit> {
        return Optional.of(TimeUnit.SECONDS);
    }

    later(): JavaFuture<string> {
        return CompletableFuture.completedFuture("later");
    }

    names(): Stream<string> {
        return Stream.of("a", "b");
    }
}
''') != null
    }
}

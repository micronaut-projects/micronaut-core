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
import io.micronaut.context.annotation.NonBinding
import io.micronaut.context.exceptions.DependencyInjectionException
import io.micronaut.context.exceptions.NonUniqueBeanException
import io.micronaut.core.annotation.AnnotationMetadata
import io.micronaut.core.annotation.AnnotationUtil
import io.micronaut.core.annotation.AnnotationValue
import io.micronaut.inject.BeanDefinition
import io.micronaut.inject.annotation.AnnotationRemapper
import io.micronaut.inject.ast.AnnotationElement
import io.micronaut.inject.ast.ClassElement
import io.micronaut.inject.qualifiers.Qualifiers
import io.micronaut.inject.visitor.TypeElementVisitor
import io.micronaut.inject.visitor.VisitorContext

import java.util.function.Function

/**
 * Qualifiers that TypeScript declares, on beans, on what a factory makes and where a bean is injected.
 */
class QualifierSpec extends AbstractTypeScriptTypeElementSpec {

    private Collection<TypeElementVisitor> visitors = []
    private List<AnnotationRemapper> remappers = []

    @Override
    protected Collection<TypeElementVisitor> getLocalTypeElementVisitors() {
        return visitors
    }

    @Override
    protected List<AnnotationRemapper> getLocalAnnotationRemappers(String packageName) {
        return remappers
    }

    private static final String GREETERS = '''
import { Prototype } from "java:io.micronaut.context.annotation";
import { Qualifier } from "java:jakarta.inject";
import { annotation } from "micronaut";

export const Default = annotation(Qualifier);
export const Special = annotation(Qualifier);

export interface Greeter {
    greet(): string;
}

@Special
@Prototype
export class DefaultGreeter implements Greeter {
    greet(): string {
        return "default";
    }
}

@Default
@Prototype
export class SpecialGreeter implements Greeter {
    greet(): string {
        return "special";
    }
}

@Prototype
export class PlainGreeter implements Greeter {
    greet(): string {
        return "plain";
    }
}
'''

    void "a qualifier given to the API as an annotation selects the beans that carry it, and by its name also a bean named after it"() {
        given:
        ApplicationContext context = buildContext(GREETERS)
        Class<?> greeter = context.classLoader.loadClass("app.Greeter")
        def alone = Qualifiers.byAnnotation(AnnotationMetadata.EMPTY_METADATA, AnnotationValue.builder("app.Default").build())
        def byName = Qualifiers.byAnnotation(AnnotationMetadata.EMPTY_METADATA, "app.Default")

        expect:
        context.getBeanDefinitions(greeter, alone)*.beanType*.simpleName == ["SpecialGreeter"]
        context.getBeanDefinitions(greeter, byName)*.beanType*.simpleName as Set == ["SpecialGreeter", "DefaultGreeter"] as Set

        and: "the lookups are cached apart"
        alone != byName
        byName != alone
        context.getBeansOfType(greeter, alone)*.greet() == ["special"]
        context.getBeansOfType(greeter, byName)*.greet() as Set == ["special", "default"] as Set
        context.findBean(greeter, alone).get().greet() == "special"

        when: "the lookup by name comes first, in a fresh context"
        context.close()
        context = buildContext(GREETERS)
        greeter = context.classLoader.loadClass("app.Greeter")

        then:
        context.getBeansOfType(greeter, byName)*.greet() as Set == ["special", "default"] as Set
        context.getBeansOfType(greeter, alone)*.greet() == ["special"]

        cleanup:
        context.close()
    }

    void "the members of a qualifier take part in a lookup, unless they do not bind"() {
        given:
        ApplicationContext context = buildContext('''
import { NonBinding, Prototype } from "java:io.micronaut.context.annotation";
import { Qualifier } from "java:jakarta.inject";
import { annotation } from "micronaut";

@Qualifier
class ChunkyMembers {
    declare realChunky: boolean;
    sea?: string = "north";
    @NonBinding description?: string;
}
export const Chunky = annotation(ChunkyMembers);

export interface Fish {
    swim(): string;
}

@Chunky({ realChunky: true, description: "a chunky cod" })
@Prototype
export class Cod implements Fish {
    swim(): string {
        return "cod";
    }
}
''')
        Class<?> fish = context.classLoader.loadClass("app.Fish")
        Class<?> chunky = context.classLoader.loadClass("app.Chunky")
        def found = { Map<String, Object> members ->
            def builder = AnnotationValue.builder(chunky)
            members.each { String name, Object value -> builder.member(name, value) }
            context.getBeanDefinitions(fish, Qualifiers.byAnnotation(AnnotationMetadata.EMPTY_METADATA, builder.build())).size()
        }

        expect: "by the value of a member, and not by another value"
        found(realChunky: true) == 1
        found(realChunky: false) == 0

        and: "a member the bean leaves at its default is the same written down"
        found(realChunky: true, sea: "north") == 1
        found(realChunky: true, sea: "baltic") == 0

        and: "a member that does not bind neither stops a match nor makes one"
        found(realChunky: true, description: "something else entirely") == 1
        found(realChunky: false, description: "a chunky cod") == 0

        cleanup:
        context.close()
    }

    void "the members of a qualifier are compared whatever their type"() {
        given:
        ApplicationContext context = buildContext('''
import { Qualifier, Singleton } from "java:jakarta.inject";
import type { int } from "micronaut";
import { annotation } from "micronaut";

export enum Kind {
    COD = "COD",
    HADDOCK = "HADDOCK"
}

@Qualifier
class ChunkyMembers {
    kind?: Kind = Kind.COD;
    kinds?: Kind[] = [Kind.COD, Kind.HADDOCK];
    seas?: string[] = ["north", "baltic"];
    weights?: int[] = [1, 2];
}
export const Chunky = annotation(ChunkyMembers);

export interface Fish {
    swim(): string;
}

@Chunky({ kind: Kind.COD, kinds: [Kind.COD, Kind.HADDOCK], seas: ["north", "baltic"], weights: [1, 2] })
@Singleton
export class Cod implements Fish {
    swim(): string {
        return "cod";
    }
}

@Singleton
export class Haddock implements Fish {
    swim(): string {
        return "haddock";
    }
}

@Singleton
export class Same {
    constructor(@Chunky({ kind: Kind.COD, kinds: [Kind.COD, Kind.HADDOCK], seas: ["north", "baltic"], weights: [1, 2] })
                private readonly fish: Fish,
                @Chunky({ kind: Kind.HADDOCK }) readonly otherKind: Fish | null,
                @Chunky({ kinds: [Kind.HADDOCK, Kind.COD] }) readonly otherKinds: Fish | null,
                @Chunky({ seas: ["north"] }) readonly otherSeas: Fish | null,
                @Chunky({ weights: [1, 3] }) readonly otherWeights: Fish | null,
                @Chunky({ seas: ["north", "baltic"] }) readonly defaults: Fish | null) {
    }

    describe(): string {
        const others = [this.otherKind, this.otherKinds, this.otherSeas, this.otherWeights];
        return this.fish.swim() + " " + others.filter(other => other !== null).length + " " + this.defaults?.swim();
    }
}
''')

        expect: "the same members resolve the bean, a difference in any of them resolves nothing, and a default is the value"
        getBean(context, "app.Same").describe() == "cod 0 cod"

        cleanup:
        context.close()
    }

    void "members that are classes and annotations are compared too"() {
        given:
        java('''
package beside;

import jakarta.inject.Qualifier;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;

@Qualifier
@Retention(RetentionPolicy.RUNTIME)
public @interface Caught {
    Class<?> by() default String.class;

    Class<?>[] all() default {String.class};

    Net net() default @Net(mesh = 3);

    Net[] nets() default {@Net(mesh = 4)};

    @Retention(RetentionPolicy.RUNTIME)
    @interface Net {
        int mesh();
    }
}
''')
        ApplicationContext context = buildContext('''
import { Caught } from "java:beside";
import { Singleton } from "java:jakarta.inject";
import { Integer, String } from "java:java.lang";

@Caught({ by: String, all: [String], net: Caught.Net({ mesh: 3 }), nets: [Caught.Net({ mesh: 4 })] })
@Singleton
export class Cod {
    swim(): string {
        return "cod";
    }
}

@Singleton
export class Nets {
    constructor(@Caught private readonly same: Cod,
                @Caught({ by: Integer }) readonly otherBy: Cod | null,
                @Caught({ all: [Integer] }) readonly otherAll: Cod | null,
                @Caught({ net: Caught.Net({ mesh: 5 }) }) readonly otherNet: Cod | null,
                @Caught({ nets: [Caught.Net({ mesh: 6 })] }) readonly otherNets: Cod | null) {
    }

    describe(): string {
        return this.same.swim() + " " + [this.otherBy, this.otherAll, this.otherNet, this.otherNets].filter(other => other !== null).length;
    }
}
''')

        expect:
        getBean(context, "app.Nets").describe() == "cod 0"

        cleanup:
        context.close()
    }

    void "a bean is injected by a qualifier without members, and by a member of one"() {
        given:
        ApplicationContext context = buildContext('''
import { NonBinding } from "java:io.micronaut.context.annotation";
import { Inject, Qualifier, Singleton } from "java:jakarta.inject";
import type { int } from "micronaut";
import { annotation } from "micronaut";

export const One = annotation(Qualifier);
export const Two = annotation(Qualifier);

@Qualifier
class CylindersMembers {
    declare value: int;
    @NonBinding description?: string;
}
export const Cylinders = annotation(CylindersMembers);

export interface Thing {
    name(): string;
}

@Singleton
@One
export class ThingOne implements Thing {
    name(): string {
        return "one";
    }
}

@Singleton
@Two
export class ThingTwo implements Thing {
    name(): string {
        return "two";
    }
}

export interface Engine {
    cylinders(): int;
}

@Singleton
@Cylinders({ value: 6, description: "6-cylinder V6 engine" })
export class V6Engine implements Engine {
    cylinders(): int {
        return 6;
    }
}

@Singleton
@Cylinders({ value: 8, description: "8-cylinder V8 engine" })
export class V8Engine implements Engine {
    cylinders(): int {
        return 8;
    }
}

@Singleton
export class DrSeuss {
    @Inject @One thing1!: Thing;
    @Inject @Two thing2!: Thing;
    @Inject @Cylinders(6) v6!: Engine;
    @Cylinders(8) v8!: Engine;
}
''')
        def bean = getBean(context, "app.DrSeuss")

        expect:
        bean.thing1.name() == "one"
        bean.thing2.name() == "two"
        bean.v6.cylinders() == 6
        bean.v8.cylinders() == 8

        cleanup:
        context.close()
    }

    void "every occurrence of a qualifier records the members that do not bind, also those it leaves out"() {
        given:
        ApplicationContext context = buildContext('''
import { NonBinding } from "java:io.micronaut.context.annotation";
import { Qualifier, Singleton } from "java:jakarta.inject";
import type { int } from "micronaut";
import { annotation } from "micronaut";

@Qualifier
class CylindersMembers {
    declare value: int;
    @NonBinding description?: string;
}
export const Cylinders = annotation(CylindersMembers);

export interface Engine {
    cylinders(): int;
}

@Cylinders(8)
@Singleton
export class V8Engine implements Engine {
    cylinders(): int {
        return 8;
    }
}

@Cylinders(6)
@Singleton
export class V6Engine implements Engine {
    cylinders(): int {
        return 6;
    }
}
''')
        def metadata = getBeanDefinition(context, "app.V8Engine").annotationMetadata
        def written = AnnotationValue.builder("app.Cylinders").value(8).member("description", "eight").build()

        expect: "the annotation lists the member, and so does the stereotype a lookup reads"
        nonBinding(metadata.getAnnotation("app.Cylinders")) == ["description", AnnotationUtil.NON_BINDING_ATTRIBUTE] as Set
        nonBinding(metadata.getAnnotation(AnnotationUtil.QUALIFIER)) == ["description", AnnotationUtil.NON_BINDING_ATTRIBUTE] as Set
        AnnotationUtil.resolveNonBindingMembers(metadata) as Set == ["description", AnnotationUtil.NON_BINDING_ATTRIBUTE] as Set

        and: "a lookup that writes the member finds the bean that left it at its default"
        context.getBeanDefinitions(context.classLoader.loadClass("app.Engine"), Qualifiers.byAnnotation(AnnotationMetadata.EMPTY_METADATA, written))*.beanType*.simpleName == ["V8Engine"]

        cleanup:
        context.close()
    }

    void "an annotation that a visitor adds records the members that do not bind"() {
        when:
        def recorded = buildClassElement("app", '''
import { NonBinding } from "java:io.micronaut.context.annotation";
import { Qualifier } from "java:jakarta.inject";
import type { int } from "micronaut";
import { annotation } from "micronaut";

@Qualifier
class CylindersMembers {
    declare value: int;
    @NonBinding description?: string;
}
export const Cylinders = annotation(CylindersMembers);

export class Engine {
}
''', "Engine") { ClassElement element ->
            element.annotate("app.Cylinders") { it.value(6) }
            [nonBinding(element.getAnnotation("app.Cylinders")), nonBinding(element.getAnnotation(AnnotationUtil.QUALIFIER))]
        }

        then:
        recorded == [["description", AnnotationUtil.NON_BINDING_ATTRIBUTE] as Set] * 2
    }

    private static final Map<String, String> MUTUAL = [
        "app/left.ts"  : '''
import { NonBinding } from "java:io.micronaut.context.annotation";
import { Qualifier } from "java:jakarta.inject";
import type { int } from "micronaut";
import { annotation } from "micronaut";
import { Right } from "./right";

@Qualifier
class LeftMembers {
    @Right(0)
    declare value: int;
    @NonBinding
    @Right(0)
    note?: string;
}
export const Left = annotation(LeftMembers);
''',
        "app/right.ts" : '''
import { NonBinding } from "java:io.micronaut.context.annotation";
import { Qualifier } from "java:jakarta.inject";
import type { int } from "micronaut";
import { annotation } from "micronaut";
import { Left } from "./left";

@Qualifier
class RightMembers {
    @Left(0)
    declare value: int;
    @NonBinding
    @Left(0)
    note?: string;
}
export const Right = annotation(RightMembers);
''',
        "app/engine.ts": '''
import { Singleton } from "java:jakarta.inject";
import { Left } from "./left";
import { Right } from "./right";

@Left(1)
@Right(2)
@Singleton
export class Engine {
}
''']

    void "two annotations whose members are annotated with each other"() {
        given:
        BeanDefinition definition = buildBeanDefinition(MUTUAL, "app.Engine")

        expect:
        nonBinding(definition.getAnnotation("app.Left")) == ["note", AnnotationUtil.NON_BINDING_ATTRIBUTE] as Set
        nonBinding(definition.getAnnotation("app.Right")) == ["note", AnnotationUtil.NON_BINDING_ATTRIBUTE] as Set
    }

    void "a remapper that reads the members of two annotations annotated with each other"() {
        given:
        int read = 0
        remappers = [new AnnotationRemapper() {
            @Override
            String getPackageName() {
                return ALL_PACKAGES
            }

            @Override
            List<AnnotationValue<?>> remap(AnnotationValue<?> annotation, VisitorContext visitorContext) {
                if (annotation.annotationName.startsWith("app.")) {
                    visitorContext.getClassElement(annotation.annotationName).ifPresent { ClassElement type ->
                        (type instanceof AnnotationElement ? type.members : type.methods).each {
                            it.annotationMetadata.annotationNames
                            read++
                        }
                    }
                }
                return [annotation]
            }
        }]
        BeanDefinition definition = buildBeanDefinition(MUTUAL, "app.Engine")

        expect:
        read > 0
        definition.hasAnnotation("app.Left")
        definition.intValue("app.Left", "value").asInt == 1
        definition.intValue("app.Right", "value").asInt == 2
    }

    void "a member that a visitor marks as not binding is recorded on the occurrences read afterwards"() {
        given:
        visitors = [new TypeElementVisitor<Object, Object>() {
            @Override
            void start(VisitorContext visitorContext) {
                visitorContext.getClassElement("app.MyQualifier").ifPresent { type ->
                    (type as AnnotationElement).members.find { it.name == "member" }.annotate(NonBinding)
                }
            }
        }]
        def metadata = buildBeanDefinition("app", "Qualified", '''
import { Qualifier, Singleton } from "java:jakarta.inject";
import type { int } from "micronaut";
import { annotation } from "micronaut";

@Qualifier
class MyQualifierMembers {
    member?: string;
    bound?: int = 0;
}
export const MyQualifier = annotation(MyQualifierMembers);

@MyQualifier({ member: "x" })
@Singleton
export class Qualified {
}
''').annotationMetadata

        expect:
        nonBinding(metadata.getAnnotation("app.MyQualifier")) == ["member", AnnotationUtil.NON_BINDING_ATTRIBUTE] as Set
        nonBinding(metadata.getAnnotation(AnnotationUtil.QUALIFIER)) == ["member", AnnotationUtil.NON_BINDING_ATTRIBUTE] as Set
    }

    void "the members that do not bind of one qualifier of a bean do not reach another qualifier of it"() {
        given:
        ApplicationContext context = buildContext('''
import { NonBinding } from "java:io.micronaut.context.annotation";
import { Inject, Qualifier, Singleton } from "java:jakarta.inject";
import type { int } from "micronaut";
import { annotation } from "micronaut";

@Qualifier
class CylindersMembers {
    declare value: int;
}
export const Cylinders = annotation(CylindersMembers);

@Qualifier
class SeriesMembers {
    @NonBinding declare value: int;
}
export const Series = annotation(SeriesMembers);

export interface Engine {
    start(): string;
}

@Cylinders(8)
@Series(10)
@Singleton
export class V8Engine implements Engine {
    start(): string {
        return "V8";
    }
}

@Singleton
export class Holder {
    @Inject @Cylinders(6) six!: Engine;
    @Inject @Cylinders(8) eight!: Engine;
}
''')
        Class<?> engine = context.classLoader.loadClass("app.Engine")
        def holder = getBeanDefinition(context, "app.Holder")
        def six = holder.injectedFields.find { it.name == "six" }.annotationMetadata
        def eight = holder.injectedFields.find { it.name == "eight" }.annotationMetadata
        def found = { String name, int value ->
            context.getBeanDefinitions(engine, Qualifiers.byAnnotation(AnnotationMetadata.EMPTY_METADATA, AnnotationValue.builder(name).value(value).build()))*.beanType*.simpleName
        }

        expect: "the cylinders are compared although the series is not"
        context.getBeanDefinitions(engine, Qualifiers.byAnnotation(eight, "app.Cylinders"))*.beanType*.simpleName == ["V8Engine"]
        context.getBeanDefinitions(engine, Qualifiers.byAnnotation(six, "app.Cylinders")).isEmpty()
        found("app.Cylinders", 8) == ["V8Engine"]
        found("app.Cylinders", 6) == []
        found("app.Series", 3) == ["V8Engine"]

        cleanup:
        context.close()
    }

    void "a factory that is primary as well as qualified makes its beans"() {
        given:
        ApplicationContext context = buildContext('''
import { Bean, Factory, Primary, Prototype } from "java:io.micronaut.context.annotation";
import { Qualifier, Singleton } from "java:jakarta.inject";
import { annotation } from "micronaut";

export const Marker = annotation(Qualifier);

export class Thing {
    constructor(private readonly called: string) {
    }

    name(): string {
        return this.called;
    }
}

@Factory
@Singleton
@Primary
@Marker
export class Things {
    @Bean
    @Prototype
    thing(): Thing {
        return new Thing("made");
    }
}
''')

        expect:
        context.getBean(context.classLoader.loadClass("app.Thing")).name() == "made"

        cleanup:
        context.close()
    }

    void "an annotation with a member that is an alias for the name, by #alias, gives its bean a qualifier"() {
        given:
        ApplicationContext context = buildContext('''
import { AliasFor, Executable, Factory } from "java:io.micronaut.context.annotation";
import { Named, Singleton } from "java:jakarta.inject";
import { Function } from "java:java.util.function";
import type { int } from "micronaut";
import { annotation } from "micronaut";

@Singleton
@Executable
class TestAnnotationMembers {
    @AliasFor({ ALIAS, member: "value" })
    value?: string;
}
export const TestAnnotation = annotation(TestAnnotationMembers);

export class Ten implements Function.Required<string, int> {
    apply(value: string): int {
        return 10;
    }
}

@Factory
export class TestFactory {
    @TestAnnotation("foo")
    myFunc(): Function.Required<string, int> {
        return new Ten();
    }
}
'''.replace("ALIAS", alias))
        BeanDefinition<?> definition = context.getBeanDefinition(Function)

        expect:
        definition.getAnnotationNameByStereotype(AnnotationUtil.QUALIFIER).get() == AnnotationUtil.NAMED
        definition.getValue(AnnotationUtil.NAMED, String).get() == "foo"
        context.getBean(Function, Qualifiers.byName("foo")).apply("x") == 10

        cleanup:
        context.close()

        where:
        alias << ["annotation: Named", 'annotationName: "jakarta.inject.Named"']
    }

    void "a qualifier is put on a factory method and an injection point more than once"() {
        given:
        ApplicationContext context = buildContext('''
import { BeanRegistration } from "java:io.micronaut.context";
import { Factory } from "java:io.micronaut.context.annotation";
import { Inject, Named, Qualifier, Singleton } from "java:jakarta.inject";
import { Repeatable } from "java:java.lang.annotation";
import { annotation } from "micronaut";

class LocationsMembers {
    declare value: (typeof Location)[];
}
export const Locations = annotation(LocationsMembers);

@Qualifier
@Repeatable(Locations)
class LocationMembers {
    declare value: string;
}
export const Location = annotation(LocationMembers);

export class Coordinate {
    constructor(private readonly called: string) {
    }

    name(): string {
        return this.called;
    }
}

@Factory
export class CoordinateFactory {
    @Singleton
    @Named
    @Location("north")
    @Location("south")
    northSouth(): Coordinate {
        return new Coordinate("North/South");
    }

    @Singleton
    @Named
    @Location("south")
    south(): Coordinate {
        return new Coordinate("South");
    }

    @Singleton
    @Named
    @Location("east")
    @Location("west")
    eastWest(): Coordinate {
        return new Coordinate("East/West");
    }
}

@Singleton
export class Navigator {
    @Inject
    @Location("north")
    @Location("south")
    northSouth!: Coordinate;

    @Inject
    @Location("north")
    north!: Coordinate;

    constructor(@Location("east") @Location("west") private readonly eastWest: Coordinate) {
    }

    names(): string {
        return `${this.northSouth.name()} ${this.north.name()} ${this.eastWest.name()}`;
    }
}

@Singleton
export class ByName {
    @Inject @Named("northSouth") northSouth!: BeanRegistration<Coordinate>;
    @Inject @Named("south") south!: BeanRegistration<Coordinate>;
    @Inject @Named("eastWest") eastWest!: BeanRegistration<Coordinate>;
}

@Singleton
export class ByLocation {
    @Inject @Location("north") @Location("south") northSouth!: BeanRegistration<Coordinate>;
    @Inject @Named("south") @Location("south") south!: BeanRegistration<Coordinate>;
    @Inject @Location("east") @Location("west") eastWest!: BeanRegistration<Coordinate>;
}

@Singleton
export class SouthOnly {
    @Inject
    @Location("south")
    south!: Coordinate;
}
''')

        expect:
        getBean(context, "app.Navigator").names() == "North/South North/South East/West"

        and:
        ["app.ByName", "app.ByLocation"].each {
            def holder = getBean(context, it)
            assert holder.eastWest.beanDefinition.declaredQualifier.toString() == "@Named('eastWest') and @Location(value=east) and @Location(value=west)"
            assert holder.northSouth.beanDefinition.declaredQualifier.toString() == "@Named('northSouth') and @Location(value=north) and @Location(value=south)"
            assert holder.south.beanDefinition.declaredQualifier.toString() == "@Named('south') and @Location(value=south)"
        }

        and: "each is found by its declared qualifier, and by its name"
        ["northSouth": ["north", "south"], "south": ["south"], "eastWest": ["east", "west"]].each { String name, List<String> locations ->
            BeanDefinition<?> definition = context.getBeanDefinition(context.classLoader.loadClass("app.Coordinate"), Qualifiers.byName(name))
            assert definition.getAnnotationValuesByName("app.Location")*.stringValue()*.get() == locations
            assert context.findBean(definition.asArgument(), definition.declaredQualifier).isPresent()
            assert context.findBean(definition.asArgument(), Qualifiers.byName(name)).isPresent()
        }

        when: "two beans have the location"
        getBean(context, "app.SouthOnly")

        then:
        def e = thrown(DependencyInjectionException)
        e.cause instanceof NonUniqueBeanException

        cleanup:
        context.close()
    }

    private static final String SERVICE = '''
import { Secondary } from "java:io.micronaut.context.annotation";
import { Order } from "java:io.micronaut.core.annotation";
import { Singleton } from "java:jakarta.inject";

export interface Service {
    name(): string;
}

'''

    private static String service(String name, String... decorators) {
        return '@Singleton\n' + decorators.join('\n') + '\nexport class ' + name + ' implements Service {\n    name(): string {\n        return "' + name + '";\n    }\n}\n\n'
    }

    void "the order decides between candidates that are all secondary, and any other candidate comes before them"() {
        given:
        ApplicationContext context = buildContext(SERVICE + service("Low", "@Secondary", "@Order(10)") + service("High", "@Secondary", "@Order(-10)") + other)

        expect:
        getBean(context, "app.Service").name() == expected

        cleanup:
        context.close()

        where:
        other                             | expected
        ""                                | "High"
        service("Regular", "@Order(100)") | "Regular"
    }

    void "candidates that are all secondary and have the same order are ambiguous"() {
        given:
        ApplicationContext context = buildContext(SERVICE + service("One", "@Secondary", "@Order(10)") + service("Two", "@Secondary", "@Order(10)"))

        when:
        getBean(context, "app.Service")

        then:
        def e = thrown(NonUniqueBeanException)
        e.message.contains("Multiple possible bean candidates found")

        cleanup:
        context.close()
    }

    private static Set<String> nonBinding(AnnotationValue<?> annotation) {
        return annotation.stringValues(AnnotationUtil.NON_BINDING_ATTRIBUTE) as Set
    }
}

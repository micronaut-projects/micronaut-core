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

import io.micronaut.aop.InterceptorKind
import io.micronaut.aop.ExactInterceptorBindingQualifier
import io.micronaut.inject.qualifiers.InterceptorBindingQualifier
import io.micronaut.context.ApplicationContext
import io.micronaut.core.annotation.AnnotationMetadata
import io.micronaut.core.annotation.AnnotationUtil
import io.micronaut.core.annotation.AnnotationValue
import io.micronaut.typescript.annotation.processing.test.fixture.Recorder

/**
 * Which interceptors an annotation binds to a method of a TypeScript bean: by the members of the annotation, by its
 * occurrences, and through an annotation that composes it. The annotations and the interceptors are TypeScript too.
 */
class InterceptorBindingSpec extends AbstractTypeScriptTypeElementSpec {

    private static final String IMPORTS = '''
import { Around, InterceptorBinding, InterceptorKind } from "java:io.micronaut.aop";
import type { MethodInterceptor, MethodInvocationContext } from "java:io.micronaut.aop";
import { NonBinding, Prototype } from "java:io.micronaut.context.annotation";
import { Repeatable } from "java:java.lang.annotation";
import { Inject, Singleton } from "java:jakarta.inject";
import type { Recorder } from "java:io.micronaut.typescript.annotation.processing.test.fixture";
import { annotation } from "micronaut";

abstract class Recording {
    @Inject
    private recorder!: Recorder;

    protected abstract label(): string;

    intercept(context: MethodInvocationContext<any, any>): any {
        this.recorder.record(`${this.label()} ${context.getMethodName()}`);
        return context.proceed();
    }
}
'''

    private static final String ZONED = '''
@Singleton
@Zone("north")
export class NorthInterceptor extends Recording implements MethodInterceptor.Required<any, any> {
    protected label(): string {
        return "north";
    }
}

@Singleton
@Zone("south")
export class SouthInterceptor extends Recording implements MethodInterceptor.Required<any, any> {
    protected label(): string {
        return "south";
    }
}
'''

    private final Recorder recorder = new Recorder()

    private List<String> recorded() {
        return recorder.recorded().collect { it.replaceAll(/ on .*/, "") }
    }

    private static List<AnnotationValue<?>> bindings(AnnotationMetadata metadata) {
        return metadata.getAnnotationValuesByName(AnnotationUtil.ANN_INTERCEPTOR_BINDING).findAll { it.stringValue().isPresent() }
    }

    void "an interceptor is bound by the members of the annotation, whose default is a member written down: #declared"() {
        given:
        ApplicationContext context = buildContext(IMPORTS + """
${around ? '@Around' : ''}
@InterceptorBinding({ kind: InterceptorKind.AROUND, bindMembers: true })
class ZoneMembers {
    value?: string = "north";
}
export const Zone = annotation(ZoneMembers);
""" + ZONED + '''
@Singleton
@Zone
export class DefaultedTarget {
    defaulted(): string {
        return "done";
    }
}

@Singleton
@Zone("north")
export class DeclaredTarget {
    declared(): string {
        return "done";
    }
}

@Singleton
@Zone("south")
export class OtherTarget {
    other(): string {
        return "done";
    }
}
''')
        context.registerSingleton(Recorder, recorder)

        when:
        String result = getBean(context, "app.DefaultedTarget").defaulted() + getBean(context, "app.DeclaredTarget").declared() + getBean(context, "app.OtherTarget").other()

        then:
        result == "donedonedone"
        recorded() == ["north defaulted", "north declared", "south other"]

        when: "the binding of a bean"
        AnnotationMetadata other = getBeanDefinition(context, "app.OtherTarget").annotationMetadata
        AnnotationMetadata defaulted = getBeanDefinition(context, "app.DefaultedTarget").annotationMetadata

        then: "is the declared one, with no memberless one that Around derives, and is the occurrence the bean has"
        bindings(other).size() == 1
        bindings(other)[0].enumValue("kind", InterceptorKind).get() == InterceptorKind.AROUND
        bindings(other)[0].booleanValue("bindMembers").get()
        bindings(other).every { !it.isPresent('$bindingValues') }
        InterceptorBindingQualifier.resolveBoundOccurrences(bindings(other)[0], other).first().stringValue().get() == "south"
        InterceptorBindingQualifier.resolveBoundOccurrences(bindings(defaulted)[0], defaulted).first().getValues().isEmpty()

        cleanup:
        context.close()

        where:
        declared                       | around
        "the annotation is Around too" | true
        "with a binding alone"         | false
    }

    void "a binding of another kind still has one derived from Around"() {
        expect:
        bindings(buildInterceptedBeanDefinition("test", "BothTarget", IMPORTS + '''
export const Both = annotation(Around, InterceptorBinding({ kind: InterceptorKind.POST_CONSTRUCT }));

@Singleton
@Both
export class BothTarget {
    work(): string {
        return "done";
    }
}
''').annotationMetadata)*.enumValue("kind", InterceptorKind)*.get().toSorted() == [InterceptorKind.AROUND, InterceptorKind.POST_CONSTRUCT].toSorted()
    }

    void "an occurrence composed by another annotation is compared on its own members"() {
        given:
        ApplicationContext context = buildContext(IMPORTS + '''
export const Zone = annotation<{ value: string }>(InterceptorBinding({ kind: InterceptorKind.AROUND, bindMembers: true }));
export const NorthZone = annotation(Zone("north"));
export const SouthZone = annotation(Zone("south"));
''' + ZONED + '''
@Singleton
@NorthZone
@SouthZone
export class BothTarget {
    both(): string {
        return "done";
    }
}

@Singleton
@NorthZone
export class NorthTarget {
    one(): string {
        return "done";
    }
}
''')
        context.registerSingleton(Recorder, recorder)
        AnnotationMetadata metadata = getBeanDefinition(context, "app.BothTarget").annotationMetadata

        when:
        getBean(context, "app.BothTarget").both()
        getBean(context, "app.NorthTarget").one()

        then:
        recorded().sort() == ["north both", "north one", "south both"]

        and: "each composing annotation keeps the occurrence it composes"
        metadata.getAnnotation("app.Zone") != null
        ["app.NorthZone", "app.SouthZone"].collect { String name ->
            metadata.getAnnotation(name).stereotypes.find { it.annotationName == "app.Zone" }.stringValue().get()
        } == ["north", "south"]

        cleanup:
        context.close()
    }

    void "a non-binding member of an annotation nested in a binding member takes no part"() {
        given:
        ApplicationContext context = buildContext(IMPORTS + '''
class ScopeMembers {
    declare value: string;

    @NonBinding
    note?: string = "";
}
export const Scope = annotation(ScopeMembers);

@Around
@InterceptorBinding({ bindMembers: true })
class ScopedMembers {
    declare value: (typeof Scope)[];
}
export const Scoped = annotation(ScopedMembers);

@Singleton
@Scoped([Scope({ value: "x", note: "interceptor" })])
export class ScopedInterceptor extends Recording implements MethodInterceptor.Required<any, any> {
    protected label(): string {
        return "scoped";
    }
}

@Singleton
export class TargetBean {
    @Scoped([Scope({ value: "x", note: "target" })])
    sameScope(): void {
    }

    @Scoped([Scope({ value: "y", note: "interceptor" })])
    otherScope(): void {
    }
}
''')
        context.registerSingleton(Recorder, recorder)
        def target = getBean(context, "app.TargetBean")

        when:
        target.sameScope()
        target.otherScope()

        then:
        recorded() == ["scoped sameScope"]

        cleanup:
        context.close()
    }

    private static String tags(boolean all, String around = "@Around") {
        return IMPORTS + """
class TagsMembers {
    declare value: (typeof Tag)[];
}
export const Tags = annotation(TagsMembers);

@Repeatable(Tags)
$around
@InterceptorBinding({ bindMembers: true, matchAllOccurrences: $all })
class TagMembers {
    declare value: string;

    @NonBinding
    description?: string = "";
}
export const Tag = annotation(TagMembers);
"""
    }

    private static String tagged(List<String> tags, String description = "") {
        return tags.collect { "@Tag({ value: \"$it\", description: \"$description\" })" }.join("\n")
    }

    void "a repeatable annotation binds by every occurrence only where it says so: #all, #of"() {
        given:
        ApplicationContext context = buildContext(tags(all) + """
@Singleton
${tagged(['a', 'b'], 'interceptor')}
export class TagInterceptor extends Recording implements MethodInterceptor.Required<any, any> {
    protected label(): string {
        return "tagged";
    }
}

@Singleton
${tagged(of, 'target')}
export class TargetBean {
    work(): string {
        return "done";
    }
}
""")
        context.registerSingleton(Recorder, recorder)

        expect:
        getBean(context, "app.TargetBean").work() == "done"
        recorded().size() == expected
        bindings(getBeanDefinition(context, "app.TagInterceptor").annotationMetadata)
            .find { it.stringValue().get() == "app.Tag" }.booleanValue("matchAllOccurrences").orElse(false) == all

        cleanup:
        context.close()

        where:
        all   | of              | expected
        false | ["a"]           | 1
        true  | ["a"]           | 0
        true  | ["a", "b"]      | 1
        true  | ["a", "b", "c"] | 1
        true  | ["b", "c"]      | 0
    }

    void "the occurrences of a method replace those of its class where every occurrence has to match: #all"() {
        given:
        ApplicationContext context = buildContext(tags(all) + '''
export const TaggedAB = annotation(Tag("a"), Tag("b"));

@Singleton
@Tag("a")
@Tag("b")
export class GroupInterceptor extends Recording implements MethodInterceptor.Required<any, any> {
    protected label(): string {
        return "group";
    }
}

@Singleton
@Tag("b")
export class BInterceptor extends Recording implements MethodInterceptor.Required<any, any> {
    protected label(): string {
        return "b";
    }
}

@Singleton
@Tag("a")
@Tag("b")
export class TargetBean {
    inherited(): void {
    }

    @Tag("b")
    narrowed(): void {
    }

    @Tag("a")
    @Tag("b")
    @Tag("c")
    widened(): void {
    }

    @Tag("c")
    @TaggedAB
    composed(): void {
    }
}

@Singleton
@Tag("a")
export class OverrideBean {
    @Tag("b")
    replaced(): void {
    }

    kept(): void {
    }
}
''')
        context.registerSingleton(Recorder, recorder)
        def target = getBean(context, "app.TargetBean")
        def overriding = getBean(context, "app.OverrideBean")

        when:
        ["inherited", "narrowed", "widened", "composed"].each { target."$it"() }
        ["replaced", "kept"].each { overriding."$it"() }

        then:
        recorded().findAll { it.startsWith("group ") }*.substring(6) == group
        recorded().findAll { it.startsWith("b ") }*.substring(2) == b
        [["replaced", "app.OverrideBean"], ["narrowed", "app.TargetBean"]].collect { String method, String type ->
            AnnotationMetadata metadata = getBeanDefinition(context, type).getRequiredMethod(method).annotationMetadata
            def binding = bindings(metadata).find { it.stringValue().get() == "app.Tag" }
            InterceptorBindingQualifier.resolveBoundOccurrences(binding, metadata, true)*.stringValue()*.get().toSet()
        } == effective

        cleanup:
        context.close()

        where:
        all   | group                                                         | b                                                         | effective
        false | ["inherited", "narrowed", "widened", "composed", "replaced", "kept"] | ["inherited", "narrowed", "widened", "composed", "replaced"] | [["a", "b"] as Set, ["a", "b"] as Set]
        true  | ["inherited", "widened", "composed"]                          | ["inherited", "narrowed", "widened", "composed", "replaced"] | [["b"] as Set, ["b"] as Set]
    }

    void "every occurrence is matched where the metadata of the target of a proxy is wrapped: #label"() {
        given:
        ApplicationContext context = buildContext(tags(true, "@Around({ proxyTarget: true })") + """
export const Label = annotation<{ value: string }>();

@Singleton
@Tag("a")
@Tag("b")
export class TagInterceptor extends Recording implements MethodInterceptor.Required<any, any> {
    protected label(): string {
        return "tagged";
    }
}

@Singleton
@Label("$label")
@Tag("a")
@Tag("b")
export class TargetBean {
    inherited(): void {
    }

    @Tag("b")
    narrowed(): void {
    }

    @Tag("a")
    @Tag("b")
    @Tag("c")
    widened(): void {
    }
}
""")
        context.registerSingleton(Recorder, recorder)
        def target = getBean(context, "app.TargetBean")

        when:
        ["inherited", "narrowed", "widened"].each { target."$it"() }

        then:
        recorded() == ["tagged inherited", "tagged widened"]

        cleanup:
        context.close()

        where:
        label << ["constant", '${label:constant}', "#{true}"]
    }

    void "methods that bind different members each have their interceptor behind a proxy of a target: lazy #lazy, per target #perTarget"() {
        given:
        ApplicationContext context = buildContext(IMPORTS + '''
@Around
@InterceptorBinding({ kind: InterceptorKind.AROUND, bindMembers: true })
class ZoneMembers {
    declare value: string;
}
export const Zone = annotation(ZoneMembers);
''' + ZONED.replace("@Singleton", "@Prototype") + """
@Singleton
@Around({ proxyTarget: true, lazy: $lazy, lazyInterceptorsPerTarget: $perTarget })
export class ZonedBean {
    @Zone("north")
    north(): string {
        return "north";
    }

    @Zone("south")
    south(): string {
        return "south";
    }
}
""")
        context.registerSingleton(Recorder, recorder)
        def bean = getBean(context, "app.ZonedBean")

        expect:
        bean.north() == "north"
        bean.south() == "south"
        recorded() == ["north north", "south south"]

        cleanup:
        context.close()

        where:
        lazy  | perTarget
        false | false
        false | true
        true  | false
        true  | true
    }

    void "beans are selected by the bindings of a TypeScript method: enum, class, list and nested members"() {
        given:
        ApplicationContext context = buildContext(tags(true, "") + '''
import { TimeUnit } from "java:java.util.concurrent";
import { String as JavaString } from "java:java.lang";
import { UUID } from "java:java.util";
import type { JavaClass } from "micronaut";

export const Labeled = annotation<{ value?: string }>(InterceptorBinding);
export const Leveled = annotation<{ value: TimeUnit }>(InterceptorBinding({ bindMembers: true }));
export const Typed = annotation<{ value: JavaClass }>(InterceptorBinding({ bindMembers: true }));
export const Listed = annotation<{ value: string[] }>(InterceptorBinding({ bindMembers: true }));

@InterceptorBinding({ bindMembers: true })
class PairMembers {
    left?: string = "";
    right?: string = "";
}
export const Pair = annotation(PairMembers);
export const LeftX = annotation(Pair({ left: "x" }));
export const RightY = annotation(Pair({ right: "y" }));
export const TaggedAB = annotation(Tag("a"), Tag("b"));

export interface Handler {
    handle(): void;
}

abstract class AbstractHandler implements Handler {
    handle(): void {
    }
}

@Singleton
@Tag({ value: "a", description: "only a" })
export class TagA extends AbstractHandler {
}

@Singleton
@Tag("a")
@Tag("b")
export class TagAB extends AbstractHandler {
}

@Singleton
@Tag("c")
@Tag("d")
export class TagCD extends AbstractHandler {
}

@Singleton
@Labeled("anything")
export class ByName extends AbstractHandler {
}

@Singleton
export class Unbound extends AbstractHandler {
}

@Singleton
@Leveled(TimeUnit.SECONDS)
export class Seconds extends AbstractHandler {
}

@Singleton
@Typed(UUID)
export class UuidTyped extends AbstractHandler {
}

@Singleton
@Listed(["x", "y"])
export class Arrayed extends AbstractHandler {
}

@Singleton
@Pair({ left: "x", right: "y" })
export class Both extends AbstractHandler {
}

@Singleton
@Pair({ left: "x" })
export class OnlyLeft extends AbstractHandler {
}

@Singleton
@TaggedAB
export class Holder {
}

@Singleton
@Tag({ value: "a", description: "point" })
@Tag("b")
@Labeled
export class Point {
    inherited(): void {
    }

    @Tag("a")
    narrowed(): void {
    }

    @Tag("z")
    other(): void {
    }
}

@Singleton
export class Members {
    @Leveled(TimeUnit.SECONDS)
    seconds(): void {
    }

    @Leveled(TimeUnit.DAYS)
    days(): void {
    }

    @Typed(UUID)
    uuid(): void {
    }

    @Typed(TimeUnit)
    unit(): void {
    }

    @Listed(["x", "y"])
    arrayed(): void {
    }

    @Listed(["y", "x"])
    reordered(): void {
    }

    @LeftX
    @RightY
    composedPair(): void {
    }
}
''')
        Closure<Set<String>> names = { ExactInterceptorBindingQualifier qualifier ->
            context.getBeansOfType(context.classLoader.loadClass("app.Handler"), qualifier)
                .collect { (it instanceof io.micronaut.aop.Intercepted ? it.getClass().superclass : it.getClass()).simpleName } as Set
        }
        Closure<Set<String>> at = { String type, String method ->
            names(ExactInterceptorBindingQualifier.of(getBeanDefinition(context, type).getRequiredMethod(method).annotationMetadata, InterceptorKind.AROUND))
        }
        Closure<AnnotationValue<?>> tag = { String value -> AnnotationValue.builder(context.classLoader.loadClass("app.Tag")).value(value).build() }
        AnnotationValue<?> composed = getBeanDefinition(context, "app.Holder").getAnnotation("app.TaggedAB")

        expect: "the occurrences of a group, the method replacing those of its class"
        at("app.Point", "inherited") == ["TagA", "TagAB", "ByName"] as Set
        at("app.Point", "narrowed") == ["TagA", "ByName"] as Set
        at("app.Point", "other") == ["ByName"] as Set

        and: "the other kinds of members"
        at("app.Members", "seconds") == ["Seconds"] as Set
        at("app.Members", "days").isEmpty()
        at("app.Members", "uuid") == ["UuidTyped"] as Set
        at("app.Members", "unit").isEmpty()
        at("app.Members", "arrayed") == ["Arrayed"] as Set
        at("app.Members", "reordered").isEmpty()
        at("app.Members", "composedPair") == ["OnlyLeft"] as Set

        and: "occurrences built at run time match what the build wrote, whatever their non-binding members"
        names(ExactInterceptorBindingQualifier.ofOccurrences([tag("a")], InterceptorKind.AROUND)) == ["TagA"] as Set
        names(ExactInterceptorBindingQualifier.ofOccurrences([tag("a"), tag("b")], InterceptorKind.AROUND)) == ["TagA", "TagAB"] as Set
        names(ExactInterceptorBindingQualifier.ofOccurrences([tag("b"), tag("c")], InterceptorKind.AROUND)).isEmpty()
        ExactInterceptorBindingQualifier.ofOccurrences([tag("a"), tag("b")], InterceptorKind.AROUND)
            .matches(getBeanDefinition(context, "app.TagAB").getAnnotationValuesByType(context.classLoader.loadClass("app.Tag")))

        and: "an annotation that composes occurrences keeps them, as the build wrote it"
        composed.stereotypes*.annotationName.count { it == "app.Tag" } == 2
        names(ExactInterceptorBindingQualifier.ofOccurrences([composed], InterceptorKind.AROUND)) == ["TagA", "TagAB"] as Set

        cleanup:
        context.close()
    }
}

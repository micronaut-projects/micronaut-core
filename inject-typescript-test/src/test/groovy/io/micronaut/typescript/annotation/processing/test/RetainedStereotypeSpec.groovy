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

import io.micronaut.context.annotation.AliasFor
import io.micronaut.core.annotation.AnnotationMetadata
import io.micronaut.core.annotation.AnnotationValue
import io.micronaut.core.annotation.Retainable
import io.micronaut.inject.annotation.AnnotationMetadataHierarchy
import io.micronaut.inject.annotation.AnnotationRemapper
import io.micronaut.inject.annotation.AnnotationTransformer
import io.micronaut.inject.annotation.MutableAnnotationMetadata
import io.micronaut.inject.annotation.NamedAnnotationTransformer
import io.micronaut.inject.ast.ClassElement
import io.micronaut.inject.visitor.VisitorContext
import jakarta.validation.Constraint
import jakarta.validation.OverridesAttribute

/**
 * An annotation of TypeScript keeps the annotations it is composed of, each with the values its members gave them.
 */
class RetainedStereotypeSpec extends AbstractTypeScriptTypeElementSpec {

    private static final String SIZE = "jakarta.validation.constraints.Size"
    private static final String NOT_NULL = "jakarta.validation.constraints.NotNull"

    private static final String IMPORTS = '''
import { AliasFor, Bean, Executable } from "java:io.micronaut.context.annotation";
import { Introspected, Retainable } from "java:io.micronaut.core.annotation";
import { Repeatable } from "java:java.lang.annotation";
import { Constraint, OverridesAttribute } from "java:jakarta.validation";
import { NotNull, Size } from "java:jakarta.validation.constraints";
import { annotation } from "micronaut";
import type { int, JavaClassLiteral } from "micronaut";
'''

    private static final String COMPOSED = '''
@Size({ min: 5 })
@NotNull
class ComposedAMembers {
    @AliasFor({ annotation: Size, member: "min", applyDefault: true })
    min?: int = 5;
}
export const ComposedA = annotation(ComposedAMembers);

@Size({ max: 50 })
class ComposedBMembers {
    @AliasFor({ annotation: Size, member: "max", applyDefault: true })
    max?: int = 50;
}
export const ComposedB = annotation(ComposedBMembers);
'''

    // What an application integrates validation with: the constraints are retained, and @OverridesAttribute is an alias
    private String strategy = "transformer"
    private Closure<List<AnnotationValue<?>>> remapping

    @Override
    protected List<AnnotationTransformer> getLocalAnnotationTransformers(String annotationName) {
        if (annotationName == Constraint.name && strategy == "transformer") {
            return [transformer(annotationName) { [retainable(it)] }]
        }
        if (annotationName == OverridesAttribute.name) {
            return [transformer(annotationName) {
                def builder = AnnotationValue.builder(AliasFor)
                it.annotationClassValue("constraint").ifPresent { builder.member("annotationName", it.name) }
                it.stringValue("name").ifPresent { builder.member("member", it) }
                it.intValue("constraintIndex").ifPresent { builder.member("index", it) }
                [builder.member("applyDefault", true).build()]
            }]
        }
        return super.getLocalAnnotationTransformers(annotationName)
    }

    @Override
    protected List<AnnotationRemapper> getLocalAnnotationRemappers(String packageName) {
        if (strategy == "remapper" && packageName == "jakarta.validation") {
            return [remapper(packageName) { value, context -> [value.annotationName == Constraint.name ? retainable(value) : value] }]
        }
        if (remapping != null && packageName == "app") {
            return [remapper(packageName, remapping)]
        }
        return super.getLocalAnnotationRemappers(packageName)
    }

    void "each annotation has the occurrence of a repeatable annotation that it is composed of: #kind"() {
        given:
        AnnotationMetadata metadata = kind == "compiled" ? compiled(COMPOSED, "@ComposedA({ min: 3 })\n@ComposedB({ max: 9 })")
            : written(COMPOSED, "@ComposedA({ min: 3 })\n@ComposedB({ max: 9 })")
        AnnotationValue<?> composedA = metadata.getAnnotation("app.ComposedA")
        AnnotationValue<?> composedB = metadata.getAnnotation("app.ComposedB")

        expect: "the flat index has both, and cannot tell whose they are"
        metadata.getAnnotationValuesByName(SIZE)*.values == [[min: 3], [max: 9]]
        metadata.getAnnotationNamesByStereotype(SIZE) == []
        metadata.getAnnotationNamesByStereotype(SIZE + '$List') as Set == ["app.ComposedA", "app.ComposedB"] as Set
        metadata.getAnnotationNamesByStereotype(NOT_NULL + '$List') == ["app.ComposedA"]

        and:
        sizes(composedA) == [[min: 3]]
        sizes(composedB) == [[max: 9]]
        composedA.stereotypes*.annotationName.every { !it.startsWith("io.micronaut.core.annotation") }
        composedA.stereotypes*.annotationName.contains(NOT_NULL)
        !composedB.stereotypes*.annotationName.contains(NOT_NULL)
        composedA.stereotypes.find { it.annotationName == SIZE }.stereotypes*.annotationName == [Constraint.name]

        where:
        kind << ["compiled", "written"]
    }

    void "an override reaches what the annotations in between are composed of"() {
        given:
        AnnotationMetadata metadata = written('''
@Size({ min: 3 })
class CMembers {
    @AliasFor({ annotation: Size, member: "min", applyDefault: true })
    min?: int = 3;
}
export const C = annotation(CMembers);

@C({ min: 2 })
class BMembers {
    @AliasFor({ annotation: C, member: "min", applyDefault: true })
    min?: int = 2;
}
export const B = annotation(BMembers);

@B({ min: 1 })
class AMembers {
    @AliasFor({ annotationName: "app.B", member: "min", applyDefault: true })
    shortest?: int = 1;
}
export const A = annotation(AMembers);
''', "@A({ shortest: 7 })")
        AnnotationValue<?> b = metadata.getAnnotation("app.A").stereotypes.find { it.annotationName == "app.B" }
        AnnotationValue<?> c = b.stereotypes.find { it.annotationName == "app.C" }

        expect:
        b.values == [min: 7]
        c.values == [min: 7]
        sizes(c) == [[min: 7]]
        metadata.getAnnotationValuesByName(SIZE)*.values == [[min: 7]]
    }

    void "an override reaches what is composed where nothing is retained as well"() {
        given:
        AnnotationMetadata metadata = written('''
export const Limit = annotation<{ min?: int }>();

@Limit({ min: 2 })
class InnerMembers {
    @AliasFor({ annotation: Limit, member: "min", applyDefault: true })
    min?: int = 2;
}
export const Inner = annotation(InnerMembers);

@Inner({ min: 1 })
class OuterMembers {
    @AliasFor({ annotation: Inner, member: "min", applyDefault: true })
    shortest?: int = 1;
}
export const Outer = annotation(OuterMembers);
''', "@Outer({ shortest: 4 })")

        expect:
        metadata.getAnnotation("app.Outer").stereotypes == null
        metadata.getAnnotation("app.Inner").values == [min: 4]
        metadata.getAnnotation("app.Limit").values == [min: 4]
    }

    void "what an annotation that is retainable is put on is retainable"() {
        given:
        AnnotationMetadata metadata = written('''
export const Family = annotation(Retainable);

@Family
class MemberMembers {
    min?: int = 0;
}
export const Member = annotation(MemberMembers);

@Member({ min: 5 })
class ComposedMembers {
    @AliasFor({ annotation: Member, member: "min", applyDefault: true })
    min?: int = 5;
}
export const Composed = annotation(ComposedMembers);
''', "@Composed({ min: 3 })")
        AnnotationValue<?> member = metadata.getAnnotation("app.Composed").stereotypes.find { it.annotationName == "app.Member" }

        expect:
        member.values == [min: 3]
        member.stereotypes*.annotationName == ["app.Family"]
    }

    void "annotations that Java does not keep for the run time are not part of what is written"() {
        given:
        java('''
package beside;

import io.micronaut.core.annotation.Retainable;
import java.lang.annotation.*;

@Retainable
@Retention(RetentionPolicy.SOURCE)
public @interface InSource {
}
''', '''
package beside;

import io.micronaut.core.annotation.Retainable;
import java.lang.annotation.*;

@Retainable
@Retention(RetentionPolicy.CLASS)
public @interface InClass {
}
''')
        AnnotationMetadata metadata = written('''
import { InClass, InSource } from "java:beside";

export const AtRunTime = annotation(Retainable);
export const Retaining = annotation(AtRunTime, InSource, InClass);
''', "@Retaining")

        expect:
        metadata.getAnnotation("app.Retaining").stereotypes*.annotationName == ["app.AtRunTime"]
    }

    void "what is retained survives #operation"() {
        given:
        AnnotationMetadata result = transform(written(COMPOSED, "@ComposedA({ min: 3 })\n@ComposedB({ max: 9 })"))

        expect:
        sizes(result.getAnnotation("app.ComposedA")) == [[min: 3]]
        sizes(result.getAnnotation("app.ComposedB")) == [[max: 9]]

        where:
        operation                        | transform
        "conversion to mutable metadata" | { AnnotationMetadata it -> MutableAnnotationMetadata.of(it) }
        "cloning mutable metadata"       | { AnnotationMetadata it -> MutableAnnotationMetadata.of(it).clone() }
        "cloning"                        | { AnnotationMetadata it -> it.clone() }
    }

    void "a hierarchy keeps what the overriding metadata retained: #kind"() {
        given:
        Closure<AnnotationMetadata> read = kind == "compiled" ? this.&compiled : this.&written
        AnnotationMetadata parent = read(COMPOSED, "@ComposedA({ min: 4 })")
        AnnotationMetadata child = read(COMPOSED, "@ComposedA({ min: 3 })")
        AnnotationMetadata merged = new AnnotationMetadataHierarchy(parent, child).merge()

        expect:
        merged.getAnnotation("app.ComposedA").values == [min: 3]
        sizes(merged.getAnnotation("app.ComposedA")) == [[min: 3]]

        where:
        kind << ["compiled", "written"]
    }

    void "an annotation that is rebuilt and merged back keeps what it retained"() {
        given:
        AnnotationMetadata metadata = MutableAnnotationMetadata.of(compiled(COMPOSED, "@ComposedA({ min: 3 })"))
        AnnotationValue<?> rebuilt = metadata.getAnnotation("app.ComposedA").mutate().member("min", 9).build()
        metadata.addDeclaredAnnotation(rebuilt.annotationName, rebuilt.values, rebuilt.retentionPolicy)

        expect:
        rebuilt.stereotypes != null
        writeAndLoadMetadata("app.Test", metadata).getAnnotation("app.ComposedA").stereotypes != null
    }

    void "occurrences of one annotation: #kind"() {
        given:
        if (kind == "those of an annotation that has several") {
            java('''
package beside;

import jakarta.validation.constraints.Size;
import java.lang.annotation.*;

@Retention(RetentionPolicy.RUNTIME)
public @interface Sizes {
    Size[] value();
}
''')
        }
        AnnotationMetadata metadata = written("""
$stereotypes
class ComposedMembers {
    @AliasFor({ annotation: Size, member: "min"$first, applyDefault: true })
    shortest?: int = 1;
    $second
}
export const Composed = annotation(ComposedMembers);
""", decorator)

        expect:
        sizes(metadata.getAnnotation("app.Composed")) == expected

        where:
        kind                                      | first        | decorator                                | expected
        "each has the override addressed to it"   | ", index: 0" | "@Composed({ shortest: 8, longest: 64 })" | [[min: 8], [max: 64]]
        "all have an override without an index"   | ""           | "@Composed({ shortest: 5 })"             | [[min: 5, max: 10], [min: 5, max: 20]]
        "those of a container"                    | ", index: 0" | "@Composed({ shortest: 8, longest: 64 })" | [[min: 8], [max: 64]]
        "those of an annotation that has several" | ", index: 0" | "@Composed({ longest: 64 })"             | [[min: 1], [max: 64]]
        stereotypes << ["@Size({ min: 1 })\n@Size({ max: 5 })",
                        "@Size({ min: 1, max: 10 })\n@Size({ min: 2, max: 20 })",
                        "@Size.List([Size({ min: 1 }), Size({ max: 5 })])",
                        "import { Sizes } from \"java:beside\";\n@Size({ min: 1 })\n@Sizes([Size({ max: 5 })])"]
        second << ["", "", "", ""].withIndex().collect { text, i -> i == 1 ? text : '@AliasFor({ annotation: Size, member: "max", index: 1, applyDefault: true })\n    longest?: int = 5;' }
    }

    void "each occurrence of an annotation that is repeated has what it is composed of"() {
        given:
        AnnotationMetadata metadata = written('''
class BoundedListMembers {
    declare value: (typeof Bounded)[];
}
export const BoundedList = annotation(BoundedListMembers);

@Size({ min: 5 })
@Repeatable(BoundedList)
class BoundedMembers {
    @AliasFor({ annotation: Size, member: "min", applyDefault: true })
    min?: int = 5;
}
export const Bounded = annotation(BoundedMembers);
''', "@Bounded({ min: 3 })\n@Bounded({ min: 7 })")

        expect:
        metadata.getAnnotationValuesByName("app.Bounded").collect { sizes(it) } == [[[min: 3]], [[min: 7]]]
    }

    void "a property of data and the parameter that declares it keep what their annotation is composed of: #kind"() {
        given:
        def introspection = buildBeanIntrospection("app", "Person", IMPORTS + '''
class LimitMembers {
    min?: int = 0;
}
export const Limit = annotation(LimitMembers);

@Retainable
class RetainedLimitMembers {
    min?: int = 0;
}
export const RetainedLimit = annotation(RetainedLimitMembers);

@RetainedLimit({ min: 5 })
class MinimumLengthMembers {
    @AliasFor({ annotation: RetainedLimit, member: "min", applyDefault: true })
    min?: int = 5;
}
export const MinimumLength = annotation(MinimumLengthMembers);
''' + source)
        def limits = { AnnotationMetadata of ->
            of.getAnnotation("app.MinimumLength").stereotypes.findAll { it.annotationName == "app.RetainedLimit" }*.values
        }

        expect:
        limits(introspection.getRequiredProperty("name", String).annotationMetadata) == [[min: 8]]
        kind != "a parameter" || limits(introspection.constructorArguments[0].annotationMetadata) == [[min: 8]]

        where:
        kind << ["a field", "a parameter", "a field of the superclass"]
        source << ['''
@Introspected
export class Person {
    @MinimumLength({ min: 8 }) name = "";
}
''', '''
@Introspected
export class Person {
    constructor(@MinimumLength({ min: 8 }) readonly name: string) {
    }
}
''', '''
@Introspected
export abstract class Named {
    @MinimumLength({ min: 8 }) name = "";
}

@Introspected
export class Person extends Named {
}
''']
    }

    void "a validation integration transforms overrides and retains the composition of constraints, with a #withWhat"() {
        given:
        strategy = withWhat
        AnnotationMetadata metadata = writeAndLoadMetadata("app.Test", parameter('''
@Constraint({ validatedBy: [] })
@Size({ min: 5 })
@NotNull
class MinimumLengthMembers {
    message?: string = "too short";
    groups?: JavaClassLiteral[] = [];
    payload?: JavaClassLiteral[] = [];

    @OverridesAttribute.List([OverridesAttribute({ constraint: Size })])
    min?: int = 3;
}
export const MinimumLength = annotation(MinimumLengthMembers);

@Constraint({ validatedBy: [] })
@Size({ max: 50 })
class MaximumLengthMembers {
    message?: string = "too long";
    groups?: JavaClassLiteral[] = [];
    payload?: JavaClassLiteral[] = [];

    @OverridesAttribute({ constraint: Size, name: "max" })
    max?: int = 9;
}
export const MaximumLength = annotation(MaximumLengthMembers);
''', "@MinimumLength @MaximumLength"))
        AnnotationValue<?> minimum = metadata.getAnnotation("app.MinimumLength")
        AnnotationValue<?> maximum = metadata.getAnnotation("app.MaximumLength")

        expect:
        sizes(minimum) == [[min: 3]]
        sizes(maximum) == [[max: 9]]
        minimum.stereotypes.count { it.annotationName == NOT_NULL } == 1
        maximum.stereotypes.count { it.annotationName == NOT_NULL } == 0
        metadata.getAnnotationValuesByName(SIZE)*.values == [[min: 3], [max: 9]]

        and: "the marker of the family is part of it, and that of Micronaut is not"
        [minimum, maximum].every { it.stereotypes*.annotationName.contains(Constraint.name) }
        [minimum, maximum].every { !it.stereotypes*.annotationName.contains(Retainable.name) }

        where:
        withWhat << ["remapper", "transformer"]
    }

    void "constraints in a container retain what they are composed of: #kind"() {
        given:
        strategy = "remapper"
        AnnotationMetadata metadata = parameter('''
class MinimumLengthListMembers {
    declare value: (typeof MinimumLength)[];
}
export const MinimumLengthList = annotation(MinimumLengthListMembers);

@Constraint({ validatedBy: [] })
@Size({ min: 5 })
@Repeatable(MinimumLengthList)
class MinimumLengthMembers {
    message?: string = "too short";
    groups?: JavaClassLiteral[] = [];
    payload?: JavaClassLiteral[] = [];

    @OverridesAttribute({ constraint: Size, name: "min" })
    min?: int = 3;
}
export const MinimumLength = annotation(MinimumLengthMembers);

@Constraint({ validatedBy: [] })
@Size.List([Size({ min: 1 }), Size({ max: 5 })])
class BoundsMembers {
    message?: string = "out of bounds";
    groups?: JavaClassLiteral[] = [];
    payload?: JavaClassLiteral[] = [];
}
export const Bounds = annotation(BoundsMembers);
''', "@MinimumLength({ min: 4 }) @MinimumLength({ min: 6 }) @Bounds")
        if (kind == "written") {
            metadata = writeAndLoadMetadata("app.Test", metadata)
        }
        List<AnnotationValue<?>> minimumLengths = metadata.getAnnotationValuesByName("app.MinimumLength")
        AnnotationValue<?> bounds = metadata.getAnnotation("app.Bounds")

        expect:
        minimumLengths*.values == [[min: 4], [min: 6]]
        minimumLengths.collect { sizes(it) } == [[[min: 4]], [[min: 6]]]
        minimumLengths.every { it.stereotypes*.annotationName.contains(Constraint.name) }

        and:
        sizes(bounds) == [[min: 1], [max: 5]]
        bounds.stereotypes.findAll { it.annotationName == SIZE }.every { it.stereotypes*.annotationName.contains(Constraint.name) }

        where:
        kind << ["compiled", "written"]
    }

    void "annotations that are the value of members, or in containers, retain what they are composed of: #kind"() {
        given:
        java('''
package beside;

import io.micronaut.core.annotation.Retainable;
import java.lang.annotation.*;

@Retainable
@Retention(RetentionPolicy.CLASS)
public @interface Hidden {
}
''')
        boolean written = kind == "written"
        def method = { String name ->
            AnnotationMetadata metadata = buildClassElement("app", IMPORTS + '''
import { Hidden } from "java:beside";

@Retainable
class LimitMembers {
    min?: int = 0;
    max?: int = 100;
}
export const Limit = annotation(LimitMembers);

class BoundedListMembers {
    declare value: (typeof Bounded)[];
}
export const BoundedList = annotation(BoundedListMembers);

@Limit({ min: 1 })
@Hidden
@Repeatable(BoundedList)
class BoundedMembers {
    @AliasFor({ annotation: Limit, member: "min", applyDefault: true })
    min?: int = 1;
}
export const Bounded = annotation(BoundedMembers);

class RangeListMembers {
    declare value: (typeof Range)[];
}
export const RangeList = annotation(RangeListMembers);

@Bounded({ min: 2 })
@Repeatable(RangeList)
class RangeMembers {
    @AliasFor({ annotation: Bounded, member: "min", applyDefault: true })
    from?: int = 2;
}
export const Range = annotation(RangeMembers);

@Range({ from: 9 })
class SpanMembers {
    @AliasFor({ annotation: Range, member: "from", applyDefault: true })
    to?: int = 9;
}
export const Span = annotation(SpanMembers);

class GroupMembers {
    declare value: (typeof Range)[];
}
export const Group = annotation(GroupMembers);

class HolderMembers {
    ranges?: (typeof Range)[] = [];
    declare single: typeof Bounded;
    groups?: (typeof Group)[] = [];
    declare list: typeof RangeList;
}
export const Holder = annotation(HolderMembers);

export class Test {
    @Range({ from: 3 })
    @Range({ from: 3 })
    @Range({ from: 7 })
    repeated(): void {
    }

    @Holder({
        ranges: [Range({ from: 4 }), Range({ from: 4 })],
        single: Bounded({ min: 5 }),
        groups: [Group([Range({ from: 6 }), Range])],
        list: RangeList([Range({ from: 8 })])
    })
    members(): void {
    }

    @Span({ to: 10 })
    spanned(): void {
    }
}
''', "Test") { ClassElement element -> MutableAnnotationMetadata.of(element.findMethod(name).get().methodAnnotationMetadata.targetAnnotationMetadata) }
            return written ? writeAndLoadMetadata("app.Test", metadata) : metadata
        }
        AnnotationMetadata repeated = method("repeated")
        AnnotationMetadata members = method("members")
        AnnotationValue<?> holder = members.getAnnotation("app.Holder")

        expect: "equal repeated occurrences are kept once, and an array member keeps both"
        repeated.getAnnotationValuesByName("app.Range").collect { tree(it) } == [range(3, written), range(7, written)]
        repeated.getAnnotationValuesByName("app.Range")*.values == [[from: 3], [from: 7]]

        and:
        holder.getAnnotations("ranges").collect { tree(it) } == [range(4, written), range(4, written)]
        holder.getAnnotations("ranges")*.values == [[from: 4], [from: 4]]
        tree(holder.getAnnotation("single").get()) == bounded(5, written)
        holder.getAnnotation("single").get().values == [min: 5]
        holder.getAnnotations("groups").collect { it.getAnnotations("value").collect { tree(it) } } ==
            [[range(6, written), [name: "Range", values: [:], stereotypes: [bounded(2, written)]]]]
        holder.getAnnotation("list").get().getAnnotations("value").collect { tree(it) } == [range(8, written)]

        and:
        tree(method("spanned").getAnnotation("app.Span")) == [name: "Span", values: [to: 10], stereotypes: [range(10, written)]]
        !members.hasStereotype("app.Range")
        !members.hasStereotype("app.Limit")

        where:
        kind << ["compiled", "written"]
    }

    void "annotations in a container that is not repeatable retain what a remapper set for them"() {
        given:
        remapping = { AnnotationValue<?> value, VisitorContext context ->
            if (value.annotationName in ["app.Contract", "app.Single"]) {
                return [retainable(value)]
            }
            List<AnnotationValue<?>> contained = value.getAnnotations("value")
            if (contained.empty) {
                return [value]
            }
            def rewritten = contained.collect { of ->
                context.getClassElement(of.annotationName).map { type ->
                    AnnotationValue<?> contract = type.getAnnotation("app.Contract")
                    if (contract == null) {
                        return of
                    }
                    def builder = of.mutate().stereotype(contract)
                    type.findAnnotation("app.Single").ifPresent { builder.stereotype(it) }
                    type.getAnnotationNamesByStereotype("app.Contract").each { name -> type.getAnnotationValuesByName(name).each { builder.stereotype(it) } }
                    return builder.build()
                }.orElse(of)
            }
            return [value.mutate().member("value", rewritten as AnnotationValue[]).build()]
        }
        def introspection = buildBeanIntrospection("app", "Holder", IMPORTS + '''
export const Contract = annotation();
export const Single = annotation();
export const Required = annotation(Contract);

class BundledListMembers {
    declare value: (typeof Bundled)[];
}
export const BundledList = annotation(BundledListMembers);

@Contract
@Required
@Single
class BundledMembers {
    message?: string = "bundle";
}
export const Bundled = annotation(BundledMembers);

class RepeatedListMembers {
    declare value: (typeof Repeated)[];
}
export const RepeatedList = annotation(RepeatedListMembers);

@Contract
@Required
@Single
@Repeatable(RepeatedList)
class RepeatedMembers {
    message?: string = "repeated";
}
export const Repeated = annotation(RepeatedMembers);

@Introspected
export class Holder {
    @BundledList([Bundled({ message: "first" }), Bundled({ message: "second" })])
    value = "";

    @Repeated({ message: "first" })
    @Repeated({ message: "second" })
    repeated = "";
}
''')
        List<AnnotationValue<?>> bundled = introspection.getRequiredProperty("value", String).getAnnotation("app.BundledList").getAnnotations("value")
        List<AnnotationValue<?>> repeated = introspection.getRequiredProperty("repeated", String).getAnnotationValuesByName("app.Repeated")

        expect:
        bundled*.values == [[message: "first"], [message: "second"]]
        repeated*.values == [[message: "first"], [message: "second"]]

        and: "the contract, the marker and the composed annotation the remapper set, as in a repeatable container"
        (bundled + repeated).collect { it.stereotypes*.annotationName.toSet() } == [["app.Contract", "app.Single", "app.Required"] as Set] * 4
        (bundled + repeated).every { it.stereotypes.findAll { it.annotationName == "app.Required" }*.stereotypes*.annotationName == [["app.Contract"]] }
    }

    private static List<Map> sizes(AnnotationValue<?> value) {
        return value.stereotypes.findAll { it.annotationName == SIZE }*.values
    }

    private static Map<String, Object> range(int from, boolean written) {
        return [name: "Range", values: [from: from], stereotypes: [bounded(from, written)]]
    }

    private static Map<String, Object> bounded(int min, boolean written) {
        List<Map<String, Object>> stereotypes = [[name: "Limit", values: [min: min], stereotypes: []]]
        if (!written) {
            stereotypes << [name: "Hidden", values: [:], stereotypes: []]
        }
        return [name: "Bounded", values: [min: min], stereotypes: stereotypes]
    }

    // The annotation with those of its stereotypes that are part of the test
    private static Map<String, Object> tree(AnnotationValue<?> annotation) {
        Map<String, List<String>> composed = [Span: ["Range"], Range: ["Bounded"], Bounded: ["Limit", "Hidden"]]
        String name = annotation.annotationName.substring(annotation.annotationName.lastIndexOf('.') + 1)
        return [name: name, values: annotation.values, stereotypes: (annotation.stereotypes ?: [])
            .findAll { (composed[name] ?: []).contains(it.annotationName.substring(it.annotationName.lastIndexOf('.') + 1)) }
            .collect { tree(it) }]
    }

    private AnnotationMetadata compiled(String declared, String decorators) {
        return buildClassElement("app", source(declared, decorators), "Test") { MutableAnnotationMetadata.of(it.targetAnnotationMetadata) }
    }

    private AnnotationMetadata written(String declared, String decorators) {
        return buildBeanDefinition("app", "Test", source(declared, decorators)).annotationMetadata.targetAnnotationMetadata
    }

    private AnnotationMetadata parameter(String declared, String decorators) {
        return buildClassElement("app", IMPORTS + declared + """
export class Test {
    register($decorators username: string): void {
    }
}
""", "Test") { MutableAnnotationMetadata.of(it.findMethod("register").get().parameters[0].targetAnnotationMetadata) }
    }

    private static String source(String declared, String decorators) {
        return IMPORTS + declared + "\n" + decorators + "\n@Bean\nexport class Test {\n}\n"
    }

    private static AnnotationValue<?> retainable(AnnotationValue<?> value) {
        return value.mutate().stereotype(AnnotationValue.builder(Retainable).build()).build()
    }

    private static NamedAnnotationTransformer transformer(String annotation, Closure<List<AnnotationValue<?>>> transformation) {
        return new NamedAnnotationTransformer() {
            @Override
            String getName() {
                return annotation
            }

            @Override
            List<AnnotationValue<?>> transform(AnnotationValue value, VisitorContext visitorContext) {
                return transformation.call(value)
            }
        }
    }

    private static AnnotationRemapper remapper(String packageOfAnnotations, Closure<List<AnnotationValue<?>>> remapped) {
        return new AnnotationRemapper() {
            @Override
            String getPackageName() {
                return packageOfAnnotations
            }

            @Override
            List<AnnotationValue<?>> remap(AnnotationValue<?> value, VisitorContext visitorContext) {
                return remapped.call(value, visitorContext)
            }
        }
    }
}

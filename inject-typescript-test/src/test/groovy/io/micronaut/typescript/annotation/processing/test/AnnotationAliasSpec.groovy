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
import io.micronaut.inject.annotation.AnnotationTransformer
import io.micronaut.inject.annotation.NamedAnnotationTransformer
import io.micronaut.inject.visitor.VisitorContext
import io.micronaut.typescript.annotation.processing.test.fixture.annotations.MyOverrides
import io.micronaut.typescript.annotation.processing.test.fixture.annotations.MyOverridesList

/**
 * Members of annotations of TypeScript that override members of the annotations they carry: with {@code @AliasFor}, or
 * with an annotation a transformer makes {@code @AliasFor} of.
 */
class AnnotationAliasSpec extends AbstractTypeScriptTypeElementSpec {

    private static final String DECLARED = '''
import { MyOverrides } from "java:io.micronaut.typescript.annotation.processing.test.fixture.annotations";
import { AliasFor, Bean, Executable } from "java:io.micronaut.context.annotation";
import { Locale, UUID } from "java:java.util";
import { Repeatable } from "java:java.lang.annotation";
import { annotation } from "micronaut";
import type { int, JavaClassLiteral } from "micronaut";

class SizeLikeMembers {
    min?: int = 0;
    max?: int = 100;
    message?: string = "size";
}
export const SizeLike = annotation(SizeLikeMembers);

class PatternLikeListMembers {
    declare value: (typeof PatternLike)[];
}
export const PatternLikeList = annotation(PatternLikeListMembers);

@Repeatable(PatternLikeList)
class PatternLikeMembers {
    declare regexp: string;
    message?: string = "pattern";
}
export const PatternLike = annotation(PatternLikeMembers);
'''

    @Override
    protected List<AnnotationTransformer> getLocalAnnotationTransformers(String annotationName) {
        if (annotationName == MyOverrides.name) {
            return [transformer(annotationName) { [toAliasFor(it)] }]
        }
        if (annotationName == MyOverridesList.name) {
            return [transformer(annotationName) { it.getAnnotations("value").collect { toAliasFor(it) } }]
        }
        return super.getLocalAnnotationTransformers(annotationName)
    }

    void "a transformed alias overrides the member of the stereotype"() {
        given:
        String composed = '''
@SizeLike({ min: 10 })
class ComposedSizeMembers {
    @MyOverrides({ constraint: SizeLike })
    min?: int = 5;

    @MyOverrides({ constraint: SizeLike, name: "max" })
    limit?: int = 50;
}
export const ComposedSize = annotation(ComposedSizeMembers);
'''
        AnnotationMetadata metadata = metadata(composed, "@ComposedSize({ min: 3, limit: 30 })")

        expect:
        metadata.hasStereotype("app.SizeLike")
        metadata.intValue("app.SizeLike", "min").asInt == 3
        metadata.intValue("app.SizeLike", "max").asInt == 30

        when: "the members are left out, and their defaults are what overrides"
        metadata = this.metadata(composed, "@ComposedSize")

        then:
        metadata.intValue("app.SizeLike", "min").asInt == 5
        metadata.intValue("app.SizeLike", "max").asInt == 50
        metadata.stringValue("app.SizeLike", "message").orElse("size") == "size"
    }

    void "repeated overrides, and one of an occurrence of a repeatable stereotype: #kind"() {
        given:
        AnnotationMetadata metadata = metadata('''
@SizeLike
@PatternLike({ regexp: "....." })
@PatternLike({ regexp: "bar" })
class ComposedZipMembers {
    @MyOverrides({ constraint: SizeLike, name: "min" })
    @MyOverrides({ constraint: SizeLike, name: "max" })
    size?: int = 5;

    @MyOverrides({ constraint: SizeLike, name: "message" })
    sizeMessage?: string = "size of 5";

    @MyOverrides({ constraint: PatternLike, name: "regexp", constraintIndex: 1 })
    regex?: string = "\\\\d*";
}
export const ComposedZip = annotation(ComposedZipMembers);
''', decorator)

        expect:
        patterns(metadata)*.stringValue("regexp")*.get() == [".....", regex]
        metadata.intValue("app.SizeLike", "min").asInt == size
        metadata.intValue("app.SizeLike", "max").asInt == size
        metadata.stringValue("app.SizeLike", "message").get() == "size of 5"

        where:
        kind          | decorator                                     | size | regex
        "the default" | "@ComposedZip"                                | 5    | "\\d*"
        "what is set" | '@ComposedZip({ size: 3, regex: "[0-9]+" })' | 3    | "[0-9]+"
    }

    void "the occurrences of a stereotype are numbered in the order they are declared: #kind"() {
        given:
        AnnotationMetadata metadata = metadata(stereotypes + """
class ComposedMembers {
    @MyOverrides({ constraint: PatternLike, name: "$name"$index })
    over?: string = "over";
}
export const Composed = annotation(ComposedMembers);
""", "@Composed")

        expect:
        patterns(metadata)*.stringValue(name)*.orElse(null) == values
        name == "regexp" || patterns(metadata)*.stringValue("regexp")*.get() == [".....", "bar"]

        where:
        kind                         | name      | index                  | values
        "of a container"             | "regexp"  | ", constraintIndex: 1" | [".....", "over"]
        "all where none is numbered" | "message" | ""                     | ["over", "over"]
        "none where there is none"   | "regexp"  | ", constraintIndex: 5" | [".....", "bar"]
        "beside a container"         | "regexp"  | ", constraintIndex: 2" | ["direct", "c0", "over"]
        stereotypes << ['@PatternLikeList([PatternLike({ regexp: "....." }), PatternLike({ regexp: "bar" })])',
                        '@PatternLike({ regexp: "....." })\n@PatternLike({ regexp: "bar" })',
                        '@PatternLike({ regexp: "....." })\n@PatternLike({ regexp: "bar" })',
                        '@PatternLike({ regexp: "direct" })\n@PatternLikeList([PatternLike({ regexp: "c0" }), PatternLike({ regexp: "c1" })])']
    }

    void "an override of an annotation that is not declared introduces it"() {
        given:
        AnnotationMetadata metadata = metadata('''
class ComposedSizeMembers {
    @MyOverrides({ constraint: SizeLike })
    min?: int = 5;
}
export const ComposedSize = annotation(ComposedSizeMembers);
''', "@ComposedSize")

        expect:
        metadata.hasStereotype("app.SizeLike")
        metadata.intValue("app.SizeLike", "min").asInt == 5
    }

    void "a stereotype that is composed itself keeps its own occurrence"() {
        given:
        AnnotationMetadata metadata = metadata('''
class SizesMembers {
    declare value: (typeof Size)[];
}
export const Sizes = annotation(SizesMembers);

@Repeatable(Sizes)
class SizeMembers {
    min?: int = 0;
    max?: int = 100;
    message?: string = "size";
}
export const Size = annotation(SizeMembers);

export const NotNullLike = annotation<{ message?: string }>();

@NotNullLike
@Size({ min: 1 })
class NotEmptyLikeMembers {
}
export const NotEmptyLike = annotation(NotEmptyLikeMembers);

@NotEmptyLike
@Size
@PatternLike({ regexp: "....." })
@PatternLike({ regexp: "bar" })
class FrenchZipMembers {
    @MyOverrides({ constraint: Size, name: "min" })
    @MyOverrides({ constraint: Size, name: "max" })
    size?: int = 5;

    @MyOverrides({ constraint: Size, name: "message" })
    sizeMessage?: string = "french size";

    @MyOverrides({ constraint: PatternLike, name: "regexp", constraintIndex: 1 })
    regex?: string = "\\\\d*";
}
export const FrenchZip = annotation(FrenchZipMembers);
''', "@FrenchZip")
        def sizes = metadata.getAnnotationValuesByName("app.Size")
        def direct = sizes.find { it.intValue("min").orElse(-1) == 5 }
        def nested = sizes.find { it.intValue("min").orElse(-1) == 1 }

        expect: "the composition is recursive"
        metadata.hasStereotype("app.NotEmptyLike")
        metadata.hasStereotype("app.NotNullLike")
        patterns(metadata)*.stringValue("regexp")*.get() == [".....", "\\d*"]

        and: "the overrides only apply to the occurrence declared on the composing annotation"
        sizes.size() == 2
        direct.intValue("max").asInt == 5
        direct.stringValue("message").get() == "french size"
        nested.intValue("max").isEmpty()
        nested.stringValue("message").isEmpty()
    }

    void "an override of a member that overrides another reaches both"() {
        given:
        AnnotationMetadata metadata = metadata('''
@SizeLike({ min: 10 })
class ComposedSizeMembers {
    @MyOverrides({ constraint: SizeLike })
    min?: int = 5;
}
export const ComposedSize = annotation(ComposedSizeMembers);

@ComposedSize
class OuterComposedMembers {
    @MyOverrides({ constraint: ComposedSize, name: "min" })
    outerMin?: int = 7;
}
export const OuterComposed = annotation(OuterComposedMembers);
''', "@OuterComposed")

        expect:
        metadata.intValue("app.ComposedSize", "min").asInt == 7
        metadata.intValue("app.SizeLike", "min").asInt == 7
    }

    void "a class overrides a class"() {
        given:
        AnnotationMetadata metadata = metadata('''
class MarkerLikeMembers {
    type?: JavaClassLiteral = Object;
    message?: string = "marker";
}
export const MarkerLike = annotation(MarkerLikeMembers);

@MarkerLike
class ComposedMarkerMembers {
    @MyOverrides({ constraint: MarkerLike, name: "type" })
    markerType?: JavaClassLiteral = Locale;
}
export const ComposedMarker = annotation(ComposedMarkerMembers);
''', decorator)

        expect:
        metadata.classValue("app.MarkerLike", "type").get() == type

        where:
        decorator                             | type
        "@ComposedMarker({ markerType: UUID })" | UUID
        "@ComposedMarker"                       | Locale
    }

    void "@AliasFor as it is written applies a default only where it says so"() {
        given:
        AnnotationMetadata metadata = metadata('''
@SizeLike({ min: 20, max: 30 })
class ComposedSizeMembers {
    @AliasFor({ annotation: SizeLike, member: "min", applyDefault: true })
    min?: int = 5;

    @AliasFor({ annotation: SizeLike, member: "max" })
    max?: int = 6;
}
export const ComposedSize = annotation(ComposedSizeMembers);
''', "@ComposedSize")

        expect:
        metadata.intValue("app.SizeLike", "min").asInt == 5
        metadata.intValue("app.SizeLike", "max").asInt == 30
    }

    void "@AliasFor as it is written names one occurrence of a stereotype, or all"() {
        given:
        AnnotationMetadata metadata = metadata('''
@PatternLike({ regexp: "first" })
@PatternLike({ regexp: "second" })
class ComposedPatternMembers {
    @AliasFor({ annotation: PatternLike, member: "regexp", index: 1 })
    declare regex: string;

    @AliasFor({ annotation: PatternLike, member: "message" })
    declare patternMessage: string;
}
export const ComposedPattern = annotation(ComposedPatternMembers);
''', '@ComposedPattern({ regex: "selected", patternMessage: "overridden" })')

        expect:
        patterns(metadata)*.stringValue("regexp")*.get() == ["first", "selected"]
        patterns(metadata)*.stringValue("message")*.get() == ["overridden", "overridden"]
    }

    // The annotations of a method of a bean
    private AnnotationMetadata metadata(String composed, String decorator) {
        return buildBeanDefinition("app", "Test", DECLARED + composed + """
@Bean
export class Test {
    $decorator
    @Executable
    getValue(): string {
        return "";
    }
}
""").getRequiredMethod("getValue").annotationMetadata
    }

    private static List<AnnotationValue<?>> patterns(AnnotationMetadata metadata) {
        return metadata.getAnnotationValuesByName("app.PatternLike")
    }

    private static AnnotationValue<AliasFor> toAliasFor(AnnotationValue<?> annotation) {
        def builder = AnnotationValue.builder(AliasFor)
        annotation.annotationClassValue("constraint").ifPresent { builder.member("annotationName", it.name) }
        annotation.stringValue("name").ifPresent { builder.member("member", it) }
        annotation.intValue("constraintIndex").ifPresent { builder.member("index", it) }
        return builder.member("applyDefault", true).build()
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
}

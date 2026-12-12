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

import io.micronaut.context.annotation.Primary
import io.micronaut.core.annotation.AnnotationValue
import io.micronaut.inject.BeanDefinition
import io.micronaut.inject.annotation.AnnotationRemapper
import io.micronaut.inject.annotation.RepeatableAnnotationRemapper
import io.micronaut.inject.ast.ClassElement
import io.micronaut.inject.visitor.VisitorContext
import io.micronaut.typescript.annotation.processing.test.fixture.implicitrepeat.ClassLegacy
import io.micronaut.typescript.annotation.processing.test.fixture.implicitrepeat.Envelope
import io.micronaut.typescript.annotation.processing.test.fixture.implicitrepeat.Holder
import io.micronaut.typescript.annotation.processing.test.fixture.implicitrepeat.ImplicitContainer
import io.micronaut.typescript.annotation.processing.test.fixture.implicitrepeat.Legacy
import io.micronaut.typescript.annotation.processing.test.fixture.implicitrepeat.MarkedLegacy
import io.micronaut.typescript.annotation.processing.test.fixture.implicitrepeat.SourceLegacy

/**
 * A container of an annotation that does not name it with {@code @Repeatable}: a remapper says that it is one, and
 * the occurrences a decorator of it holds are those of a repeatable annotation.
 */
class ImplicitContainerSpec extends AbstractTypeScriptTypeElementSpec {

    private static final String IMPORTS = '''
import { Primary } from "java:io.micronaut.context.annotation";
import { ClassLegacy, Envelope, Legacy, MarkedLegacy, SourceLegacy } from "java:io.micronaut.typescript.annotation.processing.test.fixture.implicitrepeat";
import { Repeatable } from "java:java.lang.annotation";
import { Inject, Singleton } from "java:jakarta.inject";
import { Constraint } from "java:jakarta.validation";
import { annotation } from "micronaut";
'''

    @Override
    protected List<AnnotationRemapper> getLocalAnnotationRemappers(String packageName) {
        return [new LegacyRemapper()]
    }

    private BeanDefinition define(String name, String source) {
        return buildBeanDefinition("app", name, IMPORTS + source)
    }

    void "the occurrences in a declared container are those of a repeatable annotation"() {
        when:
        BeanDefinition definition = define("Held", '''
@Singleton
@Legacy.List([Legacy("a"), Legacy("b")])
export class Held {
}
''')

        then:
        definition.getAnnotationValuesByType(Legacy)*.stringValue()*.get() == ["a", "b"]
        definition.getAnnotationValuesByName(Legacy.name).size() == 2
        definition.findRepeatableAnnotation(Legacy).get() == Legacy.List.name
        definition.synthesizeAnnotationsByType(Legacy)*.value() == ["a", "b"]
    }

    void "the remappers apply to the occurrences held in a declared container, as to a direct one"() {
        when:
        BeanDefinition definition = define("Remapped", '''
@Singleton
export class Remapped {
    @Inject
    direct(@Legacy("d") value: string): void {
    }

    @Inject
    held(@Legacy.List([Legacy("a"), Legacy("b")]) value: string): void {
    }
}
''')
        def direct = definition.injectedMethods.find { it.name == "direct" }.arguments[0]
        def held = definition.injectedMethods.find { it.name == "held" }.arguments[0]

        then:
        direct.annotationMetadata.getAnnotationValuesByType(Legacy)*.booleanValue("seen")*.orElse(false) == [true]
        held.annotationMetadata.getAnnotationValuesByType(Legacy)*.booleanValue("seen")*.orElse(false) == [true, true]
    }

    void "the occurrences a remapper produces are stored in the declared container"() {
        when:
        BeanDefinition definition = define("Made", '''
export const MakeTwoLegacy = annotation();

@Singleton
@MakeTwoLegacy
export class Made {
}
''')

        then:
        !definition.hasAnnotation("app.MakeTwoLegacy")
        definition.getAnnotationValuesByType(Legacy)*.stringValue()*.get() as Set == ["x", "y"] as Set
        definition.hasAnnotation(Legacy.List)
    }

    void "another annotation holding the repeatable annotation is not unwrapped"() {
        when:
        BeanDefinition definition = define("Wrapped", '''
@Singleton
@Envelope([Legacy("a")])
export class Wrapped {
}
''')

        then:
        definition.getAnnotation(Envelope).getAnnotations("value")*.stringValue()*.get() == ["a"]
        definition.getAnnotationValuesByType(Legacy).isEmpty()
        !definition.hasAnnotation(Legacy.List)
    }

    void "removing the annotation removes its declared container"() {
        expect:
        buildClassElement("app", IMPORTS + '''
@Legacy.List([Legacy("a"), Legacy("b")])
export class Removed {
}
''', "Removed") { ClassElement element ->
            assert element.getAnnotationValuesByType(Legacy).size() == 2
            element.removeAnnotation(Legacy)
            element.getAnnotationValuesByType(Legacy).isEmpty() && !element.hasAnnotation(Legacy.List)
        }
    }

    void "a contained occurrence takes the retention of its type"() {
        when:
        BeanDefinition definition = define("SourceHeld", '''
@Singleton
@SourceLegacy.List([SourceLegacy("a"), SourceLegacy("b")])
export class SourceHeld {
}
''')

        then:
        definition.getAnnotationValuesByName(SourceLegacy.name).isEmpty()
        !definition.hasAnnotation(SourceLegacy.name)
    }

    void "a contained occurrence of a type that is not kept, composed into an annotation that is, stays out of the metadata"() {
        when:
        BeanDefinition definition = define("ComposedSource", '''
export const Composed = annotation(SourceLegacy.List([SourceLegacy("a"), SourceLegacy("b")]));

@Singleton
@Composed
@ClassLegacy.List([ClassLegacy("c")])
export class ComposedSource {
}
''')

        then:
        definition.hasAnnotation("app.Composed")
        definition.getAnnotationValuesByName(SourceLegacy.name).isEmpty()
        !definition.hasStereotype(SourceLegacy.name)
        definition.getAnnotationValuesByName(ClassLegacy.name).isEmpty()
        !definition.hasAnnotation(ClassLegacy.name)
    }

    void "a declared container keeps the stereotypes it is supplied with, as itself and as a stereotype: #decorator"() {
        when:
        BeanDefinition definition = define("Supplied", """
export const $decorator = annotation();

@Singleton
@$decorator
export class Supplied {
}
""")

        then:
        definition.hasAnnotation(Holder) == held
        definition.getAnnotationValuesByName(occurrence.name)*.stringValue()*.get() == [value]
        definition.hasStereotype(Primary)

        where:
        decorator             | held  | occurrence   | value
        "MakeLegacyContainer" | false | Legacy       | "s"
        "MakeHeld"            | true  | Legacy       | "h"
        // the stereotype is the one the occurrences declare
        "MakeMarkedHeld"      | true  | MarkedLegacy | "m"
    }

    void "removing an occurrence clears the stereotypes it contributes"() {
        expect:
        buildClassElement("app", IMPORTS + '''
@MarkedLegacy.List([MarkedLegacy("a"), MarkedLegacy("b")])
export class Marked {
}
''', "Marked") { ClassElement element ->
            assert element.hasStereotype(Primary)
            assert element.getAnnotationValuesByType(MarkedLegacy).size() == 2
            element.removeAnnotation(MarkedLegacy)
            element.getAnnotationValuesByType(MarkedLegacy).isEmpty() && !element.hasStereotype(Primary)
        }
    }

    void "removing a repeatable stereotype removes its container"() {
        expect:
        buildClassElement("app", IMPORTS + '''
export const Composed = annotation(MarkedLegacy.List([MarkedLegacy("a"), MarkedLegacy("b")]));

@Composed
export class Removed {
}
''', "Removed") { ClassElement element ->
            assert element.getAnnotationValuesByType(MarkedLegacy).size() == 2
            assert element.hasStereotype(Primary)
            element.removeStereotype(MarkedLegacy)
            assert element.getAnnotationValuesByType(MarkedLegacy).isEmpty()
            !element.hasStereotype(MarkedLegacy.List)
        }
    }

    void "a remapper recognizes the containers of constraints that TypeScript declares, without their names"() {
        when:
        BeanDefinition definition = define("Held", '''
@Constraint({ validatedBy: [] })
class CheckMembers {
    declare value: string;
}
export const Check = annotation(CheckMembers);
export const Checks = annotation<{ value: (typeof Check)[] }>();

@Singleton
@Checks([Check("a"), Check("b")])
export class Held {
}
''')

        then:
        definition.getAnnotationValuesByName("app.Check")*.stringValue()*.get() == ["a", "b"]
        definition.findRepeatableAnnotation("app.Check").get() == "app.Checks"
        definition.hasStereotype("jakarta.validation.Constraint")
    }

    void "the container an annotation names with Repeatable comes before the one a remapper recognizes"() {
        when:
        BeanDefinition definition = define("Held", '''
export const NativeChecks = annotation<{ value: (typeof Check)[] }>();
export const OtherChecks = annotation<{ value: (typeof Check)[] }>();

@Constraint({ validatedBy: [] })
@Repeatable(NativeChecks)
class CheckMembers {
    declare value: string;
}
export const Check = annotation(CheckMembers);

@Singleton
@OtherChecks([Check("nested")])
@Check("native-a")
@Check("native-b")
export class Held {
}
''')

        then:
        definition.getAnnotationValuesByName("app.Check")*.stringValue()*.get() == ["nested", "native-a", "native-b"]
        definition.findRepeatableAnnotation("app.Check").get() == "app.NativeChecks"
    }

    void "a container that TypeScript declares is recognized by its marker, its occurrences are remapped and give their stereotypes"() {
        when:
        BeanDefinition definition = define("Held", '''
export const ContainerMarker = annotation();
export const Note = annotation<{ value: string }>(Primary);

@ContainerMarker
class NotesMembers {
    declare value: (typeof Note)[];
}
export const Notes = annotation(NotesMembers);
export const Wrapper = annotation<{ value: (typeof Note)[] }>();
export const Composing = annotation(Notes([Note("c"), Note("d")]));

@Singleton
@Notes([Note("a"), Note("b")])
export class Held {
}

@Singleton
@Composing
export class Composed {
}

@Singleton
@Wrapper([Note("a")])
export class Wrapped {
}
''')
        BeanDefinition composed = (BeanDefinition) definition.getClass().classLoader.loadClass('app.$Composed$Definition').newInstance()
        BeanDefinition wrapped = (BeanDefinition) definition.getClass().classLoader.loadClass('app.$Wrapped$Definition').newInstance()

        then:
        definition.getAnnotationValuesByName("app.Note")*.stringValue()*.get() == ["a", "b"]
        definition.getAnnotationValuesByName("app.Note")*.booleanValue("seen")*.orElse(false) == [true, true]
        definition.findRepeatableAnnotation("app.Note").get() == "app.Notes"
        definition.hasStereotype(Primary)

        and: "through an annotation that is composed of the container"
        !composed.hasAnnotation("app.Notes")
        composed.hasStereotype(Primary)
        composed.getAnnotationValuesByName("app.Note")*.stringValue()*.get() == ["c", "d"]
        composed.findRepeatableAnnotation("app.Note").get() == "app.Notes"

        and: "an annotation without the marker holds its occurrences as a member"
        wrapped.getAnnotationValuesByName("app.Note").isEmpty()
        wrapped.getAnnotationValuesByName("app.Wrapper").size() == 1
        !wrapped.hasStereotype(Primary)
    }

    static class LegacyRemapper implements RepeatableAnnotationRemapper {

        private static final List<String> SEEN = [Legacy.name, "app.Note"]

        @Override
        String getPackageName() {
            return ALL_PACKAGES
        }

        @Override
        boolean isRepeatableAnnotationContainer(AnnotationValue<?> annotation, VisitorContext visitorContext) {
            return visitorContext.getClassElement(annotation.annotationName)
                .map { it.hasDeclaredAnnotation(ImplicitContainer) || it.hasDeclaredAnnotation("app.ContainerMarker") }.orElse(false) ||
                visitorContext.getClassElement(annotation.getAnnotations("value").first().annotationName)
                    .map { it.hasDeclaredAnnotation("jakarta.validation.Constraint") }.orElse(false)
        }

        @Override
        List<AnnotationValue<?>> remap(AnnotationValue<?> annotation, VisitorContext visitorContext) {
            switch (annotation.annotationName) {
                case "app.MakeTwoLegacy":
                    return [
                        AnnotationValue.builder(Legacy.List).values(
                            AnnotationValue.builder(Legacy).value("x").build(),
                            AnnotationValue.builder(Legacy).value("y").build()
                        ).build()
                    ] as List<AnnotationValue<?>>
                case "app.MakeLegacyContainer":
                    return [
                        AnnotationValue.builder(Legacy.List)
                            .values(AnnotationValue.builder(Legacy).value("s").build())
                            .stereotypes([AnnotationValue.builder(Primary).build()])
                            .build()
                    ] as List<AnnotationValue<?>>
                case "app.MakeMarkedHeld":
                    return [
                        AnnotationValue.builder(Holder)
                            .stereotypes([
                                AnnotationValue.builder(MarkedLegacy.List)
                                    .values(AnnotationValue.builder(MarkedLegacy).value("m").build())
                                    .build()
                            ])
                            .build()
                    ] as List<AnnotationValue<?>>
                case "app.MakeHeld":
                    return [
                        AnnotationValue.builder(Holder)
                            .stereotypes([
                                AnnotationValue.builder(Legacy.List)
                                    .values(AnnotationValue.builder(Legacy).value("h").member("seen", true).build())
                                    .stereotypes([AnnotationValue.builder(Primary).build()])
                                    .build()
                            ])
                            .build()
                    ] as List<AnnotationValue<?>>
            }
            if (annotation.annotationName in SEEN && !annotation.contains("seen")) {
                // marks every occurrence it is handed, so that a feature sees which ones were remapped
                return [annotation.mutate().member("seen", true).build()] as List<AnnotationValue<?>>
            }
            return [annotation] as List<AnnotationValue<?>>
        }
    }
}

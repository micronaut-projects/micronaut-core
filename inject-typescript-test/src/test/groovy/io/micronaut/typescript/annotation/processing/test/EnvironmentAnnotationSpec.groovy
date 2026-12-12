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

import io.micronaut.aop.InterceptorBindingDefinitions
import io.micronaut.context.ApplicationContext
import io.micronaut.context.env.PropertySource
import io.micronaut.core.annotation.AnnotationClassValue
import io.micronaut.core.annotation.AnnotationMetadata
import io.micronaut.core.annotation.AnnotationUtil
import io.micronaut.inject.BeanDefinition
import io.micronaut.inject.annotation.AbstractEnvironmentAnnotationMetadata
import io.micronaut.inject.annotation.AnnotationMetadataHierarchy
import io.micronaut.inject.annotation.AnnotationMetadataSupport
import io.micronaut.inject.annotation.DefaultAnnotationMetadata
import io.micronaut.inject.annotation.EvaluatedAnnotationMetadata
import jakarta.inject.Named

import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit

/**
 * Decorators whose members have placeholders of the configuration or expressions in them.
 */
class EnvironmentAnnotationSpec extends AbstractTypeScriptTypeElementSpec {

    private static final String ROLES = '''
import { Executable, NonBinding } from "java:io.micronaut.context.annotation";
import { Inherited, Repeatable } from "java:java.lang.annotation";
import { Inject, Named, Qualifier, Singleton } from "java:jakarta.inject";
import { annotation } from "micronaut";

class RoleMembers {
    declare value: string;
    scope?: string = "${test.scope}";
    names?: string[] = [];
    aliases?: string[] = ["${test.names}"];
    unresolved?: string = "${test.missing}";
}
export const Role = annotation(RoleMembers);

class TagsMembers {
    declare value: (typeof Tag)[];
}
export const Tags = annotation(TagsMembers);

@Repeatable(Tags)
class TagMembers {
    declare value: string;
}
export const Tag = annotation(TagMembers);

@Role("${test.secure-role}")
class SecureMembers {
    level?: string = "${test.missing-level}";
}
export const Secure = annotation(SecureMembers);

export const Mark = annotation<{ value: string }>(Inherited);

@Qualifier
class ConfiguredMembers {
    declare name: string;
    @NonBinding declare defaultValue: string;
}
export const Configured = annotation(ConfiguredMembers);

@Singleton
@Role({ value: "${test.class-role}", scope: "class-scope" })
@Tag("class-tag")
export class Test {
    @Executable
    @Role("literal-role")
    literal(): void {
    }

    @Executable
    @Role({ value: "${test.method-role}", names: ["${test.names}"] })
    @Tag("method-tag-one")
    @Tag("method-tag-two")
    @Secure
    declared(): void {
    }

    @Executable
    inherited(): void {
    }
}

@Singleton
export class Dep {
}

@Mark("${test.inherited-mark}")
export class Base {
}

@Singleton
@Role("${test.class-role}")
export class WithMembers extends Base {
    @Inject
    @Role("${test.field-role}")
    field!: Dep;

    constructor(@Role("${test.argument-role}") dep: Dep) {
        super();
    }
}

@Singleton
export class Consumer {
    @Inject @Configured({ name: "plain", defaultValue: "${external.default}" }) value!: string;
    @Inject @Named("${bean.name:chosen}") named!: string;
}
'''

    private static final Map<String, Object> PROPERTIES = [
        'test.class-role'    : 'class-role',
        'test.method-role'   : 'method-role',
        'test.secure-role'   : 'secure-role',
        'test.scope'         : 'resolved-scope',
        'test.names'         : 'one,two',
        'test.field-role'    : 'field-role',
        'test.argument-role' : 'argument-role',
        'test.inherited-mark': 'inherited-mark'
    ]

    void "the placeholders in the decorators of a method are resolved, and those of the class are not declared"() {
        given:
        ApplicationContext context = buildContext(ROLES, PROPERTIES)
        BeanDefinition<?> definition = getBeanDefinition(context, "app.Test")
        AnnotationMetadata metadata = definition.getRequiredMethod("declared").annotationMetadata
        AnnotationMetadata declared = metadata.declaredMetadata
        AnnotationMetadata inherited = definition.getRequiredMethod("inherited").annotationMetadata

        expect:
        metadata instanceof AbstractEnvironmentAnnotationMetadata
        metadata.stringValue("app.Role").get() == "method-role"
        metadata.getAnnotationValuesByName("app.Tag")*.stringValue()*.get() as Set == ["method-tag-one", "method-tag-two", "class-tag"] as Set

        and:
        !declared.is(metadata)
        declared.getAnnotationValuesByName("app.Tag")*.stringValue()*.get() == ["method-tag-one", "method-tag-two"]
        declared.stringValue("app.Role").get() == "method-role"
        declared.findAnnotation("app.Role").get().stringValue().get() == "method-role"
        declared.getAnnotationValuesByStereotype("app.Role")*.annotationName == ["app.Secure"]
        declared.declaredMetadata.stringValue("app.Role").get() == "method-role"
        declared.declaredMetadata.findDeclaredAnnotation("app.Role").get().stringValue().get() == "method-role"

        and: "a method without decorators"
        inherited instanceof AbstractEnvironmentAnnotationMetadata
        inherited.stringValue("app.Role").get() == "class-role"
        !inherited.declaredMetadata.hasAnnotation("app.Role")
        inherited.declaredMetadata.stringValue("app.Role").isEmpty()

        cleanup:
        context.close()
    }

    void "the placeholders in the defaults of an annotation of TypeScript are resolved, and follow the environment"() {
        given:
        ApplicationContext context = buildContext(ROLES, PROPERTIES)
        BeanDefinition<?> definition = getBeanDefinition(context, "app.Test")
        AnnotationMetadata metadata = definition.getRequiredMethod("declared").annotationMetadata
        AnnotationMetadata backing = ((AbstractEnvironmentAnnotationMetadata) metadata).annotationMetadata
        Class<?> role = context.classLoader.loadClass("app.Role")
        Class<?> secure = context.classLoader.loadClass("app.Secure")

        expect:
        metadata.hasPropertyExpressions()
        metadata.stereotypeAnnotationNames == backing.stereotypeAnnotationNames
        metadata.stereotypeAnnotationNames.contains("app.Role")
        metadata.getAnnotationValuesByStereotype("app.Role").find { it.annotationName == "app.Role" }.stringValue().get() == "class-role"
        backing.getDefaultValues("app.Role").scope == '${test.scope}'
        metadata.getDefaultValues("app.Role").scope == "resolved-scope"
        metadata.getDefaultValue("app.Role", "scope", String).get() == "resolved-scope"
        metadata.getDefaultValue("app.Role", "value", String).isEmpty()
        metadata.getDefaultValue("app.Role", "aliases", String[]).get() == ["one", "two"] as String[]
        metadata.isRepeatableAnnotation("app.Tag")
        metadata.findRepeatableAnnotation("app.Tag").get() == "app.Tags"
        !metadata.isRepeatableAnnotation("app.Role")

        and:
        metadata.synthesize(role).value() == "method-role"
        metadata.synthesize(role).scope() == "resolved-scope"
        metadata.synthesize(role).names() == ["one", "two"] as String[]
        metadata.synthesize(role).aliases() == ["one", "two"] as String[]
        metadata.synthesizeDeclared(role).value() == "method-role"
        metadata.synthesizeAll().findAll { it.annotationType().name == "app.Role" }*.value() == ["method-role", "class-role"]
        metadata.synthesizeDeclared().findAll { it.annotationType().name == "app.Role" }*.value() == ["method-role"]
        definition.getRequiredMethod("literal").annotationMetadata.declaredMetadata.synthesize(role).value() == "literal-role"
        definition.getRequiredMethod("literal").annotationMetadata.declaredMetadata.synthesize(role).scope() == "resolved-scope"

        when:
        context.environment.addPropertySource(PropertySource.of("changed", ["test.method-role": "changed-role", "test.missing-level": "high"]))

        then:
        metadata.stringValue("app.Role").get() == "changed-role"
        metadata.synthesize(role).value() == "changed-role"
        metadata.synthesize(secure).level() == "high"

        cleanup:
        context.close()
    }

    void "the placeholders in the decorators of a class, a field and a parameter are resolved"() {
        given:
        ApplicationContext context = buildContext(ROLES, PROPERTIES)
        BeanDefinition<?> definition = getBeanDefinition(context, "app.WithMembers")
        AnnotationMetadata bean = definition.annotationMetadata
        AnnotationMetadata field = definition.injectedFields.first().annotationMetadata

        expect:
        bean instanceof AbstractEnvironmentAnnotationMetadata
        bean.stringValue("app.Mark").get() == "inherited-mark"
        bean.declaredMetadata.stringValue("app.Role").get() == "class-role"
        !bean.declaredMetadata.hasAnnotation("app.Mark")

        and:
        field instanceof AbstractEnvironmentAnnotationMetadata
        field.declaredMetadata.stringValue("app.Role").get() == "field-role"
        definition.constructor.arguments.first().annotationMetadata.stringValue("app.Role").get() == '${test.argument-role}'
        definition.constructor.arguments.first().annotationMetadata.hasPropertyExpressions()

        cleanup:
        context.close()
    }

    void "a qualifier that is selected by its stereotype keeps its values"() {
        given:
        ApplicationContext context = buildContext(ROLES, PROPERTIES)
        BeanDefinition<?> definition = getBeanDefinition(context, "app.Consumer")
        AnnotationMetadata value = definition.injectedFields.find { it.name == "value" }.annotationMetadata
        AnnotationMetadata named = definition.injectedFields.find { it.name == "named" }.annotationMetadata
        def qualifiers = value.getAnnotationValuesByStereotype(AnnotationUtil.QUALIFIER)

        expect:
        value.getAnnotationNamesByStereotype(AnnotationUtil.QUALIFIER) == ["app.Configured"]
        qualifiers*.stringValue("name")*.get() == ["plain"]
        qualifiers[0].values["defaultValue"] == '${external.default}'
        named.getAnnotationValuesByStereotype(AnnotationUtil.QUALIFIER)[0].stringValue().get() == "chosen"
        named.findAnnotation(Named).get().stringValue().get() == "chosen"

        cleanup:
        context.close()
    }

    void "a method answers for itself where an unrelated decorator has an expression in it: #expression"() {
        given:
        ApplicationContext context = buildContext("""
import { Executable } from "java:io.micronaut.context.annotation";
import { UUID, Locale } from "java:java.util";
import { TimeUnit } from "java:java.util.concurrent";
import { Singleton } from "java:jakarta.inject";
import { annotation } from "micronaut";
import type { int, JavaClassLiteral, long } from "micronaut";

class ZoneMembers {
    value?: string = "default";
    priority?: int = 0;
    timeout?: long = 0;
    ratio?: number = 0;
    enabled?: boolean = false;
    tags?: string[] = [];
    unit?: TimeUnit = TimeUnit.SECONDS;
    units?: TimeUnit[] = [];
    type?: JavaClassLiteral = Object;
    types?: JavaClassLiteral[] = [];
}
export const Zone = annotation(ZoneMembers);
export const ExpressionCarrier = annotation<{ value: string }>();

@Singleton
@Zone("class")
export class Zoned {
    @Zone
    @ExpressionCarrier("$expression")
    @Executable
    defaulted(): void {
    }

    @Zone({
        value: "method", priority: 3, timeout: 4, ratio: 0.5, enabled: true, tags: ["a", "b"],
        unit: TimeUnit.MINUTES, units: [TimeUnit.HOURS], type: UUID, types: [Locale]
    })
    @ExpressionCarrier("$expression")
    @Executable
    declared(): void {
    }
}
""")
        getBean(context, "app.Zoned")
        BeanDefinition<?> definition = getBeanDefinition(context, "app.Zoned")
        AnnotationMetadata defaulted = definition.getRequiredMethod("defaulted").annotationMetadata
        AnnotationMetadata declared = definition.getRequiredMethod("declared").annotationMetadata
        Class<?> zone = context.classLoader.loadClass("app.Zone")
        Class<?> carrier = context.classLoader.loadClass("app.ExpressionCarrier")

        expect: "the metadata is wrapped where there is an expression"
        [defaulted, declared].every { (it instanceof EvaluatedAnnotationMetadata) == evaluated }
        [defaulted, declared].every { it.targetAnnotationMetadata instanceof AnnotationMetadataHierarchy }
        declared.stringValue(carrier).get() == carried
        declared.synthesize(carrier).value() == carried

        and: "the annotation is synthesized from the method, and a member it leaves out is read from the class"
        defaulted.synthesize(zone).value() == "default"
        defaulted.synthesizeDeclared(zone).value() == "default"
        [defaulted, defaulted.targetAnnotationMetadata].every {
            it.stringValue(zone).get() == "class" && it.getValue(zone, String).get() == "class" && it.getAnnotation(zone).stringValue().get() == "class"
        }

        and:
        declared.synthesize(zone).value() == "method"
        declared.synthesize(zone, zone.name).value() == "method"
        declared.stringValue(zone).get() == "method"
        declared.getAnnotation(zone).stringValue().get() == "method"
        declared.intValue(zone, "priority").asInt == 3
        declared.longValue(zone, "timeout").asLong == 4L
        declared.doubleValue(zone, "ratio").asDouble == 0.5d
        declared.booleanValue(zone, "enabled").get()
        declared.isTrue(zone, "enabled")
        declared.stringValues(zone, "tags") == ["a", "b"] as String[]
        declared.enumValue(zone, "unit", TimeUnit).get() == TimeUnit.MINUTES
        declared.enumValues(zone, "units", TimeUnit) == [TimeUnit.HOURS] as TimeUnit[]
        declared.classValue(zone, "type").get() == UUID
        declared.classValues(zone, "types") == [Locale] as Class[]

        cleanup:
        context.close()

        where:
        expression   | evaluated | carried
        '#{ 1 + 1 }' | true      | "2"
        'plain'      | false     | "plain"
    }

    void "that a decorator has an expression in it is kept by a copy: #expression"() {
        given:
        BeanDefinition<?> definition = buildBeanDefinition("app", "Expr", """
import { Singleton } from "java:jakarta.inject";
import { annotation } from "micronaut";

export const Custom = annotation<{ value: string }>();

@Singleton
@Custom("$expression")
export class Expr {
}
""")
        AnnotationMetadata metadata = definition.annotationMetadata.targetAnnotationMetadata

        expect:
        metadata instanceof DefaultAnnotationMetadata
        metadata.hasEvaluatedExpressions() == evaluated
        metadata.clone().hasEvaluatedExpressions() == evaluated
        metadata.declaredMetadata.hasEvaluatedExpressions() == evaluated

        where:
        expression   | evaluated
        '#{ 1 + 1 }' | true
        'plain'      | false
    }

    void "the classes written for a bean do not depend on the annotation types that code that ran in the JVM registered"() {
        given: "as an application in the JVM of an embedded compiler does"
        AnnotationMetadataSupport.registerAnnotationType(new AnnotationClassValue<>(InterceptorBindingDefinitions))
        Map<String, byte[]> written = buildOutput("app", '''
import { Around } from "java:io.micronaut.aop";
import { Singleton } from "java:jakarta.inject";
import { annotation } from "micronaut";

export const Advised = annotation(Around);

@Singleton
export class Service {
    @Advised
    work(): string {
        return "work";
    }
}
''')

        expect:
        new String(written['app/$Service$Definition$Exec.class'], StandardCharsets.ISO_8859_1).contains("registerAnnotationType")
    }
}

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

import io.micronaut.aop.Intercepted
import io.micronaut.aop.InterceptorBinding
import io.micronaut.aop.InterceptorKind
import io.micronaut.context.ApplicationContext
import io.micronaut.core.annotation.AnnotationMetadata
import io.micronaut.core.annotation.AnnotationUtil
import io.micronaut.core.annotation.AnnotationValue
import io.micronaut.inject.AdvisedBeanType
import io.micronaut.inject.BeanDefinition
import io.micronaut.inject.annotation.AnnotationMapper
import io.micronaut.inject.annotation.AnnotationTransformer
import io.micronaut.inject.annotation.NamedAnnotationMapper
import io.micronaut.inject.annotation.NamedAnnotationTransformer
import io.micronaut.inject.qualifiers.Qualifiers
import io.micronaut.inject.visitor.VisitorContext
import io.micronaut.inject.writer.BeanDefinitionWriter
import io.micronaut.typescript.annotation.processing.test.fixture.Recorder
import spock.lang.PendingFeature

import java.lang.classfile.ClassFile
import java.lang.classfile.attribute.RuntimeInvisibleAnnotationsAttribute
import java.lang.classfile.attribute.RuntimeVisibleAnnotationsAttribute

/**
 * Advice around the methods of a TypeScript class: which annotations bind it, which methods have it, and what the
 * definition of the advised bean says.
 */
class AroundAdviceSpec extends AbstractTypeScriptTypeElementSpec {

    private static final String IMPORTS = '''
import { Around, InterceptorBean, InterceptorBinding, InterceptorKind } from "java:io.micronaut.aop";
import type { Interceptor, InvocationContext, MethodInterceptor, MethodInvocationContext } from "java:io.micronaut.aop";
import { Executable, NonBinding, Value } from "java:io.micronaut.context.annotation";
import { OneObject } from "java:io.micronaut.context.typescript";
import { Inject, Singleton } from "java:jakarta.inject";
import type { Recorder } from "java:io.micronaut.typescript.annotation.processing.test.fixture";
import { annotation, provided } from "micronaut";
import type { bytes, int } from "micronaut";

abstract class Recording {
    @Inject
    protected recorder!: Recorder;

    intercept(context: InvocationContext<any, any>): any {
        this.recorder.record(this.constructor.name);
        return context.proceed();
    }
}
'''

    private static final String TX = IMPORTS + '''
export const Tx = annotation(Around);

@Singleton
@InterceptorBean(Tx)
export class TxInterceptor implements MethodInterceptor.Required<any, any> {
    @Inject
    private recorder!: Recorder;

    intercept(context: MethodInvocationContext<any, any>): any {
        this.recorder.record("tx " + context.getMethodName());
        const result = context.proceed();
        return typeof result === "string" ? `tx(${result})` : result;
    }
}
'''

    private final Recorder recorder = new Recorder()
    private Map<String, AnnotationMapper> mappers = [:]
    private Map<String, AnnotationTransformer> transformers = [:]

    @Override
    protected List<AnnotationMapper> getLocalAnnotationMappers(String annotationName) {
        return mappers[annotationName] == null ? [] : [mappers[annotationName]]
    }

    @Override
    protected List<AnnotationTransformer> getLocalAnnotationTransformers(String annotationName) {
        return transformers[annotationName] == null ? [] : [transformers[annotationName]]
    }

    private List<String> recorded() {
        return recorder.recorded().collect { it.replaceAll(/ on .*/, "") }
    }

    private ApplicationContext contextOf(String source, Map<String, Object> properties = [:]) {
        ApplicationContext context = buildContext(source, properties)
        context.registerSingleton(Recorder, recorder)
        return context
    }

    // what the interceptors recorded while a method of a bean was called
    private List<String> during(ApplicationContext context, String type, String method) {
        def bean = getBean(context, type)
        int before = recorded().size()
        bean."$method"()
        return recorded().drop(before).sort()
    }

    void "the constructor of an advised bean keeps the annotations of its parameters: #level"() {
        given:
        String source = TX + """
$onClass
@Singleton
export class MyBean {
    constructor(@Value("\${foo.bar}") private readonly val: string) {
    }

    $onMethod
    someMethod(someVal: string): string {
        return this.val + " " + someVal;
    }
}
"""
        BeanDefinition definition = buildInterceptedBeanDefinition("test", "MyBean", source)
        def arguments = definition.constructor.arguments

        expect:
        !definition.abstract
        definition.injectedFields.empty
        arguments*.name == ["val", '$beanResolutionContext', '$beanContext', '$qualifier', '$interceptors', '$interceptorRegistry']
        arguments[0].annotationMetadata.stringValue(io.micronaut.context.annotation.Value).get() == '${foo.bar}'
        arguments[4].annotationMetadata.getAnnotation(AnnotationUtil.ANN_INTERCEPTOR_BINDING_QUALIFIER)
            .getAnnotations(AnnotationMetadata.VALUE_MEMBER, InterceptorBinding)[0].stringValue().get() == "test.Tx"

        when:
        ApplicationContext context = contextOf(source, ["foo.bar": "test"])

        then:
        getBean(context, "app.MyBean").someMethod("foo") == "tx(test foo)"

        cleanup:
        context?.close()

        where:
        level           | onClass | onMethod
        "on the class"  | "@Tx"   | ""
        "on the method" | ""      | "@Tx"
    }

    void "the definition of an advised bean names the class and has the bindings of its annotations"() {
        given:
        String source = IMPORTS + '''
export const Mutating = annotation<{ value: string }>(Around);
export const TestBinding = annotation(Around);

@Singleton
@Mutating("someVal")
@TestBinding
export class MyBean {
    test(): void {
    }

    bytes(value: bytes): bytes {
        return value;
    }
}
'''
        BeanDefinition definition = buildInterceptedBeanDefinition("test", "MyBean", source)
        def reference = definition.class.classLoader.loadClass('test.$MyBean' + BeanDefinitionWriter.CLASS_SUFFIX + '$Intercepted' + BeanDefinitionWriter.CLASS_SUFFIX).newInstance()
        def values = definition.getAnnotationValuesByType(InterceptorBinding)

        expect:
        values*.stringValue()*.get().toSorted() == ["test.Mutating", "test.TestBinding"]
        values.every { it.enumValue("kind", InterceptorKind).get() == InterceptorKind.AROUND }
        definition instanceof AdvisedBeanType
        definition.interceptedType.name == "test.MyBean"
        reference instanceof AdvisedBeanType
        reference.interceptedType.name == "test.MyBean"
        definition.findMethod("bytes", byte[]).get().returnType.type == byte[]

        when: "the type that has the advice"
        def written = ClassFile.of().parse(buildOutput("test", source)['test/$MyBean$Definition$Intercepted.class'])
        List<String> annotations = []
        written.attributes().each { attribute ->
            if (attribute instanceof RuntimeInvisibleAnnotationsAttribute || attribute instanceof RuntimeVisibleAnnotationsAttribute) {
                annotations.addAll(attribute.annotations()*.className()*.stringValue())
            }
        }

        then: "is marked as generated once"
        annotations.count { it.contains("Generated") } == 1
    }

    void "an annotation binds an interceptor by Around, by InterceptorBinding, through an annotation that has it, through a mapper and a transformer"() {
        given:
        mappers["app.Mapped"] = new NamedAnnotationMapper() {
            @Override
            String getName() {
                return "app.Mapped"
            }

            @Override
            List<AnnotationValue<?>> map(AnnotationValue annotation, VisitorContext visitorContext) {
                return [AnnotationValue.builder(InterceptorBinding).value("app.Mapped").build()]
            }
        }
        transformers["app.MyInterceptorBinding"] = new NamedAnnotationTransformer() {
            @Override
            String getName() {
                return "app.MyInterceptorBinding"
            }

            @Override
            List<AnnotationValue<?>> transform(AnnotationValue annotation, VisitorContext visitorContext) {
                return [AnnotationValue.builder(InterceptorBinding).member("kind", InterceptorKind.AROUND).member("bindMembers", true).build()]
            }
        }
        ApplicationContext context = contextOf(IMPORTS + '''
export const First = annotation(Around);
export const Second = annotation(Around);
export const Composed = annotation(First);
export const Bound = annotation(InterceptorBinding);
export const Mapped = annotation();
export const MyInterceptorBinding = annotation();
export const Numbered = annotation<{ num: int }>(MyInterceptorBinding);

@Singleton
@InterceptorBean(First)
export class FirstInterceptor extends Recording implements Interceptor.Required<any, any> {
}

@Singleton
@InterceptorBean(Second)
export class SecondInterceptor extends Recording implements Interceptor.Required<any, any> {
}

@Singleton
@InterceptorBean([First, Second])
export class BothInterceptor extends Recording implements Interceptor.Required<any, any> {
}

@Singleton
@InterceptorBinding(Bound)
export class BoundInterceptor extends Recording implements Interceptor.Required<any, any> {
}

@Singleton
export class UnboundInterceptor extends Recording implements Interceptor.Required<any, any> {
}

@Singleton
@InterceptorBean(Mapped)
export class MappedInterceptor extends Recording implements Interceptor.Required<any, any> {
}

@Singleton
@Numbered({ num: 1 })
export class OneInterceptor extends Recording implements Interceptor.Required<any, any> {
}

@Singleton
@Numbered({ num: 2 })
export class TwoInterceptor extends Recording implements Interceptor.Required<any, any> {
}

@Singleton
export class MyBean {
    @First
    first(): void {
    }

    @Second
    second(): void {
    }

    @First
    @Second
    both(): void {
    }

    @Composed
    composed(): void {
    }

    @Mapped
    mapped(): void {
    }

    @Numbered({ num: 1 })
    numbered(): void {
    }

    plain(): void {
    }
}

@Singleton
@Bound
export class BoundBean {
    test(): void {
    }
}

@Singleton
@First
export class AroundBean {
    test(): void {
    }
}
''')

        expect:
        getBean(context, "app.MyBean") instanceof Intercepted
        getBean(context, "app.BoundBean") instanceof Intercepted
        during(context, "app.MyBean", "first") == ["FirstInterceptor"]
        during(context, "app.MyBean", "second") == ["SecondInterceptor"]

        and: "an interceptor that names two annotations runs where there are both"
        during(context, "app.MyBean", "both") == ["BothInterceptor", "FirstInterceptor", "SecondInterceptor"]
        during(context, "app.MyBean", "composed") == ["FirstInterceptor"]
        during(context, "app.MyBean", "mapped") == ["MappedInterceptor"]
        during(context, "app.MyBean", "numbered") == ["OneInterceptor"]
        during(context, "app.MyBean", "plain") == []
        during(context, "app.BoundBean", "test") == ["BoundInterceptor"]
        during(context, "app.AroundBean", "test") == ["FirstInterceptor"]

        cleanup:
        context.close()
    }

    void "a member of the annotation of a method replaces that of its class, and a non-binding one takes no part"() {
        given:
        ApplicationContext context = contextOf(IMPORTS + '''
@InterceptorBinding({ bindMembers: true })
class TestMembers {
    declare num: int;

    @NonBinding
    debug?: boolean = false;
}
export const TestAnn = annotation(TestMembers);

@Singleton
@InterceptorBean(TestAnn)
@TestAnn({ num: 1, debug: true })
export class OneInterceptor extends Recording implements Interceptor.Required<any, any> {
}

@Singleton
@InterceptorBean(TestAnn)
@TestAnn({ num: 2 })
export class TwoInterceptor extends Recording implements Interceptor.Required<any, any> {
}

@Singleton
@TestAnn({ num: 1, debug: false })
export class MyBean {
    test(): void {
    }

    @TestAnn({ num: 2 })
    test2(): void {
    }
}
''')

        expect:
        during(context, "app.MyBean", "test") == ["OneInterceptor"]
        during(context, "app.MyBean", "test2") == ["TwoInterceptor"]

        cleanup:
        context.close()
    }

    void "interceptors with several bindings, some of them inherited from a Java interface"() {
        given:
        java('''
package missiles;

import io.micronaut.aop.*;
import java.lang.annotation.*;

@Inherited
@Retention(RetentionPolicy.RUNTIME)
@InterceptorBinding(kind = InterceptorKind.AROUND)
public @interface UFO {
}
''', '''
package missiles;

import io.micronaut.aop.*;
import java.lang.annotation.*;

@UFO
@Inherited
@Retention(RetentionPolicy.RUNTIME)
@InterceptorBinding(kind = InterceptorKind.AROUND)
public @interface MissileAnn {
}
''', '''
package missiles;

@MissileAnn
public interface Missile {
    void fire();
}
''')
        ApplicationContext context = contextOf(IMPORTS + '''
import { Missile, MissileAnn, UFO } from "java:missiles";

export const Deadly = annotation(InterceptorBinding({ kind: InterceptorKind.AROUND }));
export const Fast = annotation(InterceptorBinding({ kind: InterceptorKind.AROUND }));
export const Slow = annotation(InterceptorBinding({ kind: InterceptorKind.AROUND }));

@Fast
@Deadly
@Singleton
export class FastAndDeadlyMissile implements Missile {
    fire(): void {
    }
}

@Deadly
@Singleton
export class DeadlyMissile implements Missile {
    fire(): void {
    }
}

@Deadly
@Singleton
export class GuidedMissile implements Missile {
    @Slow
    lockAndFire(): void {
    }

    @Fast
    fire(): void {
    }
}

@Slow
@Deadly
@Singleton
export class SlowMissile implements Missile {
    fire(): void {
    }
}

@Fast
@Deadly
@MissileAnn
@Singleton
export class FastDeadlyInterceptor extends Recording implements Interceptor.Required<any, any> {
}

@Slow
@Deadly
@MissileAnn
@Singleton
export class SlowDeadlyInterceptor extends Recording implements Interceptor.Required<any, any> {
}

@Deadly
@UFO
@Singleton
export class DeadlyInterceptor extends Recording implements Interceptor.Required<any, any> {
}

@UFO
@Singleton
export class UFOInterceptor extends Recording implements Interceptor.Required<any, any> {
}
''')

        expect:
        during(context, "app.GuidedMissile", "fire") == ["DeadlyInterceptor", "FastDeadlyInterceptor", "UFOInterceptor"]
        during(context, "app.GuidedMissile", "lockAndFire") == ["DeadlyInterceptor", "SlowDeadlyInterceptor", "UFOInterceptor"]
        during(context, "app.FastAndDeadlyMissile", "fire") == ["DeadlyInterceptor", "FastDeadlyInterceptor", "UFOInterceptor"]
        during(context, "app.SlowMissile", "fire") == ["DeadlyInterceptor", "SlowDeadlyInterceptor", "UFOInterceptor"]
        during(context, "app.DeadlyMissile", "fire") == ["DeadlyInterceptor", "UFOInterceptor"]

        cleanup:
        context.close()
    }

    void "advice and annotations a class has from a Java interface and from an abstract class"() {
        given:
        java('''
package contract;

import io.micronaut.aop.*;
import java.lang.annotation.*;

@Inherited
@Retention(RetentionPolicy.RUNTIME)
@InterceptorBinding
public @interface TestAnn {
}
''', '''
package contract;

import io.micronaut.context.annotation.Executable;
import java.lang.annotation.*;

@Inherited
@Retention(RetentionPolicy.RUNTIME)
public @interface Kept {
}
''', '''
package contract;

import io.micronaut.context.annotation.Executable;

public interface ContractService {
    @TestAnn
    String interfaceServiceMethod();

    @TestAnn
    <E extends Enum<E>> E returned();

    @TestAnn
    <E extends Enum<E>> String given(E param);

    @Kept
    @Executable
    String keptMethod();
}
''', '''
package contract;

public interface Parent<ParentIdT> {
    default String updateResource(String request, ParentIdT parentId) {
        return "ok";
    }
}
''', '''
package contract;

public interface Middle<ParentIdT> extends Parent<ParentIdT> {
    @Override
    default String updateResource(String request, ParentIdT parentId) {
        return Parent.super.updateResource(request, parentId);
    }
}
''')
        String source = TX + '''
import { ContractService, Middle, TestAnn } from "java:contract";

@Singleton
@InterceptorBean(TestAnn)
export class TestInterceptor extends Recording implements Interceptor.Required<any, any> {
}

export abstract class BaseService {
    @Tx
    baseServiceMethod(): string {
        return "base";
    }
}

@Tx
export abstract class BaseAnnotatedService {
}

@Singleton
export class Service extends BaseService implements ContractService {
    @Tx
    serviceMethod(): string {
        return "service";
    }

    interfaceServiceMethod(): string {
        return "interface";
    }

    returned<E>(): E {
        return null as E;
    }

    given<E>(param: E): string {
        return "given";
    }

    keptMethod(): string {
        return "kept";
    }
}

@Singleton
@Tx
export class Generic implements Middle.Required<string> {
    test(): void {
    }
}

@Singleton
@Tx
export class Kept implements ContractService {
    interfaceServiceMethod(): string {
        return "interface";
    }

    returned<E>(): E {
        return null as E;
    }

    given<E>(param: E): string {
        return "given";
    }

    keptMethod(): string {
        return "kept";
    }
}
'''
        Map<String, BeanDefinition> definitions = buildBeanDefinitions("app", source)
        ApplicationContext context = contextOf(source)
        def service = getBean(context, "app.Service")

        expect: "an abstract class is no bean"
        !definitions.keySet().any { it.startsWith('$BaseService$') || it.startsWith('$BaseAnnotatedService$') }

        and:
        service.serviceMethod() == "tx(service)"
        service.baseServiceMethod() == "tx(base)"
        during(context, "app.Service", "interfaceServiceMethod") == ["TestInterceptor"]
        during(context, "app.Service", "returned") == ["TestInterceptor"]

        when:
        int before = recorded().size()

        then:
        service.given(null) == "given"
        recorded().drop(before) == ["TestInterceptor"]
        during(context, "app.Service", "keptMethod") == []

        and: "a method that implements a Java method has its annotations"
        definitions['$Kept$Definition$Intercepted$Definition'].getRequiredMethod("keptMethod").hasAnnotation("contract.Kept")
        definitions['$Kept$Definition$Intercepted$Definition'].executableMethods*.name.sort() == ["given", "interfaceServiceMethod", "keptMethod", "returned"]

        and: "a default method of a generic Java interface is advised"
        getBean(context, "app.Generic").updateResource("request", "parent") == "tx(ok)"

        cleanup:
        context?.close()
    }

    void "advice around a method that other advice implements"() {
        given:
        ApplicationContext context = contextOf(IMPORTS + '''
export const Introduced = annotation(InterceptorBinding({ kind: InterceptorKind.INTRODUCTION }));
export const Advised = annotation(InterceptorBinding);

@Singleton
@InterceptorBean(Introduced)
export class StubIntroduction implements Interceptor.Required<any, any> {
    @Inject
    private recorder!: Recorder;

    intercept(context: InvocationContext<any, any>): any {
        this.recorder.record("StubIntroduction");
        return 10;
    }
}

@Singleton
@InterceptorBean(Advised)
export class TestInterceptor extends Recording implements Interceptor.Required<any, any> {
}

@Singleton
@Introduced
export abstract class MyBean {
    @Advised
    test(): int {
        return provided();
    }
}
''')

        expect:
        getBean(context, "app.MyBean") instanceof Intercepted
        getBean(context, "app.MyBean").test() == 10
        recorded() == ["TestInterceptor", "StubIntroduction"]

        cleanup:
        context.close()
    }

    void "advice on a class the configuration is bound to for each name, and on a generic class"() {
        given:
        String source = TX + '''
import { EachProperty, Parameter } from "java:io.micronaut.context.annotation";

@EachProperty("somebeans.here")
export class MyBean {
    constructor(@Parameter readonly name: string) {
    }

    @Tx
    test(): string {
        return this.name;
    }
}

export class BaseEntity {
    id = "";
}

export interface IBeanValidator<T> {
    isValid(entity: T): boolean;
}

export abstract class BaseService<T> implements IBeanValidator<T> {
    isValid(entity: T): boolean {
        return true;
    }
}

@Singleton
@Tx
export class BaseEntityService<T extends BaseEntity> extends BaseService<T> {
}
'''
        BeanDefinition generic = buildInterceptedBeanDefinition("test", "BaseEntityService", source)
        ApplicationContext context = contextOf(source, ["somebeans.here.abc.x": "123", "somebeans.here.xyz.x": "123"])
        Class<?> type = context.classLoader.loadClass("app.MyBean")

        expect:
        context.getBean(type, Qualifiers.byName("abc")) instanceof Intercepted
        context.getBean(type, Qualifiers.byName("abc")).test() == "tx(abc)"
        context.getBean(type, Qualifiers.byName("xyz")).test() == "tx(xyz)"
        generic.getTypeArguments("test.BaseService")[0].type.name == "test.BaseEntity"
        generic.executableMethods*.name == ["isValid"]

        cleanup:
        context?.close()
    }

    void "advice on a static method that is executable is refused"() {
        expect:
        buildErrors("test", TX + '''
@Singleton
export class MyBean {
    @Tx
    @Executable
    static fixed(): string {
        return "fixed";
    }
}
''').any { it.contains("declared static") }

        and: "a method with a # name takes no decorator"
        buildErrors("test", TX + '''
@Singleton
export class MyBean {
    @Tx
    #hidden(): string {
        return "hidden";
    }
}
''').any { it.contains("TS1206") }
    }

    @PendingFeature(reason = "The Java type of the class is written without a method for the one it inherits, whose parameter Java types differently, and does not compile")
    void "an inherited method that takes more than the Java method of an interface implements it"() {
        given:
        ApplicationContext context = contextOf(IMPORTS + '''
export const Tx = annotation(Around);

@Singleton
@InterceptorBean(Tx)
export class TxInterceptor extends Recording implements MethodInterceptor.Required<any, any> {
}

@Singleton
export class MyBean {
    @Tx
    test(): string {
        return "tested";
    }
}
''')

        expect:
        getBean(context, "app.MyBean").test() == "tested"
        recorded() == ["TxInterceptor"]

        cleanup:
        context.close()
    }

    @PendingFeature(reason = "The model leaves out a private method, and with it the decorator, so nothing says that the advice does not run")
    void "advice on a private method is refused"() {
        expect:
        buildErrors("test", TX + '''
@Singleton
export class MyBean {
    @Tx
    private test(): string {
        return "never";
    }
}
''').any { it.contains("Method annotated as executable but is declared private") }
    }

    @PendingFeature(reason = "A protected method is no method of the Java type unless it overrides one of a Java class, so advice does not run around it")
    void "advice on a protected method runs, as in Java"() {
        given:
        ApplicationContext context = contextOf(TX + '''
@Singleton
export class MyBean {
    @Tx
    protected hidden(): string {
        return "hidden";
    }

    call(): string {
        return this.hidden();
    }
}
''')

        expect:
        getBean(context, "app.MyBean").call() == "tx(hidden)"

        cleanup:
        context.close()
    }

    void "the protected methods of a class with advice are left alone"() {
        given:
        ApplicationContext context = contextOf(TX + '''
@Singleton
@Tx
export class MyBean {
    protected hidden(): string {
        return "hidden";
    }

    call(): string {
        return this.hidden();
    }
}
''')

        expect:
        getBeanDefinition(context, "app.MyBean").executableMethods*.name == ["call"]
        getBean(context, "app.MyBean").call() == "tx(hidden)"

        cleanup:
        context.close()
    }

    private static final String ACCESSORS = TX + '''
@Singleton
@Tx
@OneObject
export class Named {
    private held = "n";

    get name(): string {
        return this.held;
    }

    set name(value: string) {
        this.held = value;
    }

    rename(): string {
        this.name = "m";
        return this.name;
    }
}

@Singleton
@OneObject
export class Getting {
    private held = "n";

    @Tx
    get name(): string {
        return this.held;
    }

    set name(value: string) {
        this.held = value;
    }
}
'''

    void "advice on an accessor runs where Java calls it"() {
        given:
        ApplicationContext context = contextOf(ACCESSORS)
        def named = getBean(context, "app.Named")
        def getting = getBean(context, "app.Getting")

        expect:
        getBeanDefinition(context, "app.Named").executableMethods*.name.sort() == ["getName", "rename", "setName"]
        getBeanDefinition(context, "app.Getting").executableMethods*.name == ["getName"]

        when:
        named.setName("a")
        getting.setName("b")

        then:
        named.getName() == "tx(a)"
        getting.getName() == "tx(b)"
        recorded() == ["tx setName", "tx getName", "tx getName"]

        cleanup:
        context.close()
    }

    @PendingFeature(reason = "JsBean puts advice in front of the functions of the object, and an accessor is no function: a property TypeScript reads is not advised")
    void "advice on an accessor runs where TypeScript reads and assigns the property"() {
        given:
        ApplicationContext context = contextOf(ACCESSORS)

        expect:
        getBean(context, "app.Named").rename() == "tx(tx(m))"
        recorded() == ["tx rename", "tx setName", "tx getName"]

        cleanup:
        context.close()
    }

    void "the proxies of a prototype share the methods and the values kept for them: #type"() {
        given:
        java('''
package kept;

import io.micronaut.aop.*;
import jakarta.inject.Singleton;
import java.util.*;

@Singleton
public class KeepInterceptor implements MethodInterceptor<Object, Object> {
    public final List<Object> methods = new ArrayList<>();
    public final List<Object> values = new ArrayList<>();
    public final List<Object> unevaluated = new ArrayList<>();

    @Override
    public Object intercept(MethodInvocationContext<Object, Object> context) {
        methods.add(context.getExecutableMethod());
        values.add(context.getCachedValue(Probe.class, m -> new Probe(m.stringValue("app.Kept", "name").orElse(null))));
        unevaluated.add(context.getCachedUnevaluatedValue(Probe.class, m -> new Probe(m.stringValue("app.Kept", "name").orElse(null))));
        return context.proceed();
    }

    public record Probe(String name) {
    }
}
''')
        ApplicationContext context = contextOf('''
import { Around } from "java:io.micronaut.aop";
import { Prototype, Type } from "java:io.micronaut.context.annotation";
import { KeepInterceptor } from "java:kept";
import { annotation } from "micronaut";

export const Kept = annotation<{ name?: string; label?: string }>(Around, Type(KeepInterceptor));
export const KeptTarget = annotation(Around({ proxyTarget: true }), Type(KeepInterceptor));
export const KeptPerTarget = annotation(Around({ proxyTarget: true, lazyInterceptorsPerTarget: true }), Type(KeepInterceptor));

@Prototype
export class Proto {
    @Kept({ name: "proto" })
    work(): string {
        return "w";
    }
}

@Prototype
export class Evaluated {
    @Kept({ name: "evaluated", label: "#{ 'x' }" })
    work(): string {
        return "w";
    }
}

@Prototype
@KeptTarget
export class Target {
    work(): string {
        return "w";
    }
}

@Prototype
@KeptPerTarget
export class PerTarget {
    work(): string {
        return "w";
    }
}
''')
        def interceptor = context.getBean(context.classLoader.loadClass("kept.KeepInterceptor"))
        def first = getBean(context, type)
        def second = getBean(context, type)

        expect:
        !first.is(second)
        [first.work(), second.work()] == ["w", "w"]
        interceptor.methods.size() == 2
        interceptor.methods[0].is(interceptor.methods[1])
        interceptor.values[0].is(interceptor.values[1]) == evaluatedOnce
        interceptor.unevaluated[0].is(interceptor.unevaluated[1])
        interceptor.unevaluated[0].name() == name

        cleanup:
        context.close()

        where:
        type            | name        | evaluatedOnce
        "app.Proto"     | "proto"     | true
        "app.Evaluated" | "evaluated" | false
        "app.Target"    | null        | true
        "app.PerTarget" | null        | true
    }
}

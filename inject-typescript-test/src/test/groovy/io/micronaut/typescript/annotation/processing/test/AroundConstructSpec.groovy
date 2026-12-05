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
import io.micronaut.core.annotation.AnnotationValue
import io.micronaut.inject.annotation.AnnotationTransformer
import io.micronaut.inject.annotation.NamedAnnotationTransformer
import io.micronaut.inject.visitor.VisitorContext
import io.micronaut.typescript.annotation.processing.test.fixture.Recorder

/**
 * Advice around the creation of a TypeScript bean. Java constructs the generated type of the class inside the advice;
 * the JavaScript object of an event loop is created with the arguments the Java object was. TypeScript has no
 * decorator on a constructor, so the advice is put on the class.
 */
class AroundConstructSpec extends AbstractTypeScriptTypeElementSpec {

    private static final String IMPORTS = '''
import { Around, AroundConstruct, InterceptorBean, InterceptorBinding, InterceptorKind, Introduction } from "java:io.micronaut.aop";
import type { ConstructorInterceptor, ConstructorInvocationContext, Interceptor, InvocationContext, MethodInterceptor, MethodInvocationContext } from "java:io.micronaut.aop";
import { Factory, Parameter, Prototype } from "java:io.micronaut.context.annotation";
import { OneObject } from "java:io.micronaut.context.typescript";
import { Environment } from "java:io.micronaut.context.env";
import { PostConstruct, PreDestroy } from "java:jakarta.annotation";
import { Inject, Singleton } from "java:jakarta.inject";
import type { Recorder } from "java:io.micronaut.typescript.annotation.processing.test.fixture";
import { annotation } from "micronaut";
import type { int } from "micronaut";
'''

    private static final String RECORDING = '''
abstract class Recording {
    @Inject
    protected recorder!: Recorder;

    protected run(context: InvocationContext<any, any>): any {
        this.recorder.record(`${this.constructor.name} ${context.getParameterValues().length}`);
        return context.proceed();
    }
}

@Singleton
@InterceptorBean(TestAnn)
export class ConstructInterceptor extends Recording implements ConstructorInterceptor.Required<any> {
    intercept(context: ConstructorInvocationContext<any>): any {
        return this.run(context);
    }
}

@Singleton
@InterceptorBean(TestAnn)
export class MethodsInterceptor extends Recording implements MethodInterceptor.Required<any, any> {
    intercept(context: MethodInvocationContext<any, any>): any {
        return this.run(context);
    }
}

@Singleton
export class AnotherInterceptor extends Recording implements Interceptor.Required<any, any> {
    intercept(context: InvocationContext<any, any>): any {
        return this.run(context);
    }
}

@Singleton
export class Dependency {
    name(): string {
        return "dependency";
    }
}
'''

    private final Recorder recorder = new Recorder()
    private Map<String, AnnotationTransformer> transformers = [:]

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

    void "a constructor interceptor runs as the bean is created and a method interceptor as it is called: #around"() {
        given:
        ApplicationContext context = contextOf(IMPORTS + """
export const TestAnn = annotation(${around}AroundConstruct);
$RECORDING

@Singleton
@InterceptorBean(TestAnn)
export class TypeSpecificInterceptor implements ConstructorInterceptor.Required<MyBean> {
    @Inject
    private recorder!: Recorder;

    intercept(context: ConstructorInvocationContext<MyBean>): MyBean {
        this.recorder.record("TypeSpecificInterceptor");
        return context.proceed()!;
    }
}

@Singleton
@TestAnn
export class MyBean {
    constructor(private readonly environment: Environment) {
    }

    test(): string {
        return "tested";
    }
}

export class MyOtherBean {
    name(): string {
        return "other";
    }
}

@Factory
export class MyFactory {
    @TestAnn
    @Singleton
    test(environment: Environment): MyOtherBean {
        return new MyOtherBean();
    }
}
""")

        when:
        def bean = getBean(context, "app.MyBean")

        then:
        (bean instanceof Intercepted) == !around.empty
        recorded().sort() == ["ConstructInterceptor 1", "TypeSpecificInterceptor"]

        when:
        bean.test() == "tested"

        then:
        recorded().drop(2) == (around ? ["MethodsInterceptor 0"] : [])

        when: "a factory makes a bean"
        int before = recorded().size()
        def other = getBean(context, "app.MyOtherBean")

        then: "which is no bean of the type an interceptor may name"
        recorded().drop(before) == ["ConstructInterceptor 1"]
        other.name() == "other"

        cleanup:
        context.close()

        where:
        around << ["", "Around, ", "Around({ proxyTarget: true }), "]
    }

    void "the arguments of the constructor of an advised bean, also those of a bean with parameters"() {
        given:
        ApplicationContext context = contextOf(IMPORTS + """
export const TestAnn = annotation(Around, AroundConstruct);
$RECORDING

@Singleton
export class Helper {
    name(): string {
        return "helper";
    }
}

@Singleton
@TestAnn
export class MyBean {
    constructor(private readonly dependency: Dependency, private readonly helper: Helper) {
    }

    test(): string {
        return this.dependency.name() + "-" + this.helper.name();
    }
}

@Prototype
@TestAnn
export class MyParametrizedBean {
    constructor(private readonly dependency: Dependency, private readonly helper: Helper, @Parameter private readonly name: string) {
    }

    test(): string {
        return this.name + "-" + this.dependency.name() + "-" + this.helper.name();
    }
}
""")

        when:
        def bean = getBean(context, "app.MyBean")

        then:
        bean instanceof Intercepted
        bean.test() == "dependency-helper"
        recorded() == ["ConstructInterceptor 2", "MethodsInterceptor 0"]

        when:
        def parametrized = context.createBean(context.classLoader.loadClass("app.MyParametrizedBean"), [name: "value"])

        then:
        parametrized instanceof Intercepted
        parametrized.test() == "value-dependency-helper"
        recorded().drop(2) == ["ConstructInterceptor 3", "MethodsInterceptor 0"]

        cleanup:
        context.close()
    }

    void "advice around the construction of an introduction, an interceptor a factory makes and one bound by members"() {
        given:
        transformers["app.MyInterceptorBinding"] = new NamedAnnotationTransformer() {
            @Override
            String getName() {
                return "app.MyInterceptorBinding"
            }

            @Override
            List<AnnotationValue<?>> transform(AnnotationValue annotation, VisitorContext visitorContext) {
                return [AnnotationValue.builder(InterceptorBinding).member("kind", InterceptorKind.AROUND_CONSTRUCT).member("bindMembers", true).build()]
            }
        }
        ApplicationContext context = contextOf(IMPORTS + """
export const TestAnn = annotation(Introduction, AroundConstruct);
export const Made = annotation(AroundConstruct);
export const MyInterceptorBinding = annotation();
export const Numbered = annotation<{ num: int }>(MyInterceptorBinding);
$RECORDING

@Singleton
@InterceptorBean(TestAnn)
export class Introducer implements MethodInterceptor.Required<any, any> {
    intercept(context: MethodInvocationContext<any, any>): any {
        return "good";
    }

    getOrder(): int {
        return 10;
    }
}

@Singleton
@TestAnn
export abstract class MyBean {
    constructor(private readonly dependency: Dependency) {
    }

    abstract test(): string;

    both(): string {
        return this.test() + " " + this.dependency.name();
    }
}

export class MadeInterceptor implements ConstructorInterceptor.Required<any> {
    constructor(private readonly recorder: Recorder) {
    }

    intercept(context: ConstructorInvocationContext<any>): any {
        this.recorder.record("MadeInterceptor");
        return context.proceed();
    }
}

@Factory
export class InterceptorFactory {
    constructor(private readonly recorder: Recorder) {
    }

    @InterceptorBean(Made)
    aroundIntercept(): MadeInterceptor {
        return new MadeInterceptor(this.recorder);
    }
}

@Singleton
@Made
export class MadeBean {
}

@Singleton
@Numbered({ num: 1 })
export class OneInterceptor extends Recording implements ConstructorInterceptor.Required<any> {
    intercept(context: ConstructorInvocationContext<any>): any {
        return this.run(context);
    }
}

@Singleton
@Numbered({ num: 2 })
export class TwoInterceptor extends Recording implements ConstructorInterceptor.Required<any> {
    intercept(context: ConstructorInvocationContext<any>): any {
        return this.run(context);
    }
}

@Singleton
@Numbered({ num: 1 })
export class NumberedBean {
}
""")

        when:
        def bean = getBean(context, "app.MyBean")

        then:
        bean instanceof Intercepted
        recorded() == ["ConstructInterceptor 1"]
        bean.both() == "good dependency"

        when:
        int before = recorded().size()
        getBean(context, "app.MadeBean")
        getBean(context, "app.NumberedBean")

        then:
        recorded().drop(before) == ["MadeInterceptor", "OneInterceptor 0"]

        cleanup:
        context.close()
    }

    private static final String STAGED = '''
@Singleton
@InterceptorBinding({ value: Staged, kind: InterceptorKind.AROUND_CONSTRUCT })
export class OuterInterceptor implements ConstructorInterceptor.Required<any> {
    @Inject
    private recorder!: Recorder;

    intercept(context: ConstructorInvocationContext<any>): any {
        this.recorder.record("A before proceed");
        const made = context.proceed();
        this.recorder.record("A after proceed");
        return made;
    }

    getOrder(): int {
        return 1;
    }
}

@Singleton
@InterceptorBinding({ value: Staged, kind: InterceptorKind.AROUND_CONSTRUCT })
export class InnerInterceptor implements ConstructorInterceptor.Required<any> {
    @Inject
    private recorder!: Recorder;

    intercept(context: ConstructorInvocationContext<any>): any {
        this.recorder.record("B before proceed");
        const made = context.proceed();
        this.recorder.record("B after proceed");
        return made;
    }

    getOrder(): int {
        return 2;
    }
}

@Singleton
@InterceptorBinding(Staged)
export class AroundInterceptor implements MethodInterceptor.Required<any, any> {
    intercept(context: MethodInvocationContext<any, any>): any {
        return context.isAbstract() ? "introduced" : context.proceed();
    }
}

@Singleton
export class Dependency {
    name(): string {
        return "dependency";
    }
}
'''

    void "the JavaScript object is created, injected and told after the construction interceptors: #what"() {
        given:
        ApplicationContext context = contextOf(IMPORTS + """
export const Staged = annotation(InterceptorBinding({ kind: InterceptorKind.AROUND_CONSTRUCT })$binding);
$STAGED

@Prototype
@OneObject
@Staged
export $kind class Service {
    @Inject
    private field!: Dependency;

    constructor(private readonly recorder: Recorder, private readonly dependency: Dependency) {
        recorder.record("target constructor");
    }

    @Inject
    $access setDependency(dependency: Dependency): void {
        this.recorder.record("target setter injection, field injected: " + (this.field !== undefined));
    }

    @PostConstruct
    $access init(): void {
        this.recorder.record("target postConstruct");
    }

    ${kind ? 'abstract introduced(): string;' : ''}

    state(): string {
        return this.field.name();
    }
}
""")
        def service = getBean(context, "app.Service")

        expect: "Java constructs its object inside the advice, and the JavaScript object follows"
        recorded() == ["A before proceed", "B before proceed", "B after proceed", "A after proceed", "target constructor",
            "target setter injection, field injected: true", "target postConstruct"]
        (service instanceof Intercepted) == proxied
        service.state() == "dependency"
        !kind || service.introduced() == "introduced"

        cleanup:
        context.close()

        where:
        what                      | binding                         | kind       | access    | proxied
        "a bean without a proxy"  | ""                              | ""         | ""        | false
        "private members"         | ""                              | ""         | "private" | false
        "an around proxy"         | ", Around"                      | ""         | ""        | true
        "a proxy of a target"     | ", Around({ proxyTarget: true })" | ""       | ""        | true
        "an introduction"         | ", Introduction"                | "abstract" | ""        | true
    }

    void "an interceptor that rejects the bean prevents its injection, its object and its method after injection"() {
        given:
        ApplicationContext context = contextOf(IMPORTS + """
export const Staged = annotation(AroundConstruct);

@Singleton
@InterceptorBean(Staged)
export class Rejecting implements ConstructorInterceptor.Required<any> {
    @Inject
    private recorder!: Recorder;

    intercept(context: ConstructorInvocationContext<any>): any {
        context.proceed();
        this.recorder.record("rejected");
        throw new RangeError("rejected");
    }
}

@Singleton
@OneObject
@Staged
export class Service {
    constructor(private readonly recorder: Recorder) {
        recorder.record("constructed");
    }

    @Inject
    setRecorder(recorder: Recorder): void {
        recorder.record("injected");
    }

    @PostConstruct
    init(): void {
        this.recorder.record("initialized");
    }
}
""")

        when:
        getBean(context, "app.Service")

        then:
        def e = thrown(Exception)
        e.message.contains("rejected")
        recorded() == ["rejected"]

        cleanup:
        context.close()
    }

    void "an interceptor of the construction also intercepts what runs after it and before destruction, as one instance"() {
        given:
        ApplicationContext context = contextOf(IMPORTS + """
export const Tracked = annotation(InterceptorBinding({ kind: InterceptorKind.AROUND_CONSTRUCT }), InterceptorBinding({ kind: InterceptorKind.POST_CONSTRUCT }),
    InterceptorBinding({ kind: InterceptorKind.PRE_DESTROY }));

@Prototype
@OneObject
@InterceptorBinding({ value: Tracked, kind: InterceptorKind.AROUND_CONSTRUCT })
@InterceptorBinding({ value: Tracked, kind: InterceptorKind.POST_CONSTRUCT })
@InterceptorBinding({ value: Tracked, kind: InterceptorKind.PRE_DESTROY })
export class TrackingInterceptor implements Interceptor.Required<any, any> {
    private readonly id: number;

    constructor(private readonly recorder: Recorder) {
        this.id = recorder.next();
    }

    intercept(context: InvocationContext<any, any>): any {
        this.recorder.record(this.id + ":" + context.getKind().name());
        return context.proceed();
    }
}

@Prototype
@OneObject
@Tracked
export class Service {
    @Inject
    private recorder!: Recorder;

    @PostConstruct
    init(): void {
        this.recorder.record("init");
    }

    @PreDestroy
    close(): void {
        this.recorder.record("close");
    }
}

@Factory
export class Products {
    @Prototype
    @Tracked
    product(): Product {
        return new Product();
    }
}

export class Product {
    name(): string {
        return "product";
    }
}
""")

        when:
        def registration = context.getBeanRegistration(context.classLoader.loadClass("app.Service"), null)

        then:
        recorded() == ["1:AROUND_CONSTRUCT", "1:POST_CONSTRUCT", "init"]

        when:
        context.destroyBean(registration)

        then:
        recorded().drop(3) == ["1:PRE_DESTROY", "close"]

        when: "a factory makes a bean"
        def product = getBean(context, "app.Product")

        then:
        product.name() == "product"
        recorded().drop(5)[0] == "2:AROUND_CONSTRUCT"

        cleanup:
        context.close()
    }
}

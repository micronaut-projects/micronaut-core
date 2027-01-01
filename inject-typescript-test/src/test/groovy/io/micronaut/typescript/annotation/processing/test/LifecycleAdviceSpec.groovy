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
import io.micronaut.context.ApplicationContext
import io.micronaut.context.exceptions.BeanCreationException
import io.micronaut.inject.BeanDefinition
import io.micronaut.inject.qualifiers.Qualifiers
import io.micronaut.typescript.annotation.processing.test.fixture.Recorder
import spock.lang.PendingFeature

/**
 * Advice around the methods Micronaut calls after it injected a TypeScript bean and before it destroys one. The
 * interceptors are TypeScript too. Micronaut runs the advice while the bean is created, when it has no event loops
 * yet: the methods of the class run on the objects of the loops when the advice is done.
 */
class LifecycleAdviceSpec extends AbstractTypeScriptTypeElementSpec {

    private static final String IMPORTS = '''
import { Around, AroundConstruct, InterceptorBean, InterceptorBinding, InterceptorKind, Introduction } from "java:io.micronaut.aop";
import type { ConstructorInterceptor, ConstructorInvocationContext, Interceptor, InvocationContext, MethodInterceptor, MethodInvocationContext } from "java:io.micronaut.aop";
import { InterceptionTarget } from "java:io.micronaut.context";
import { EachBean, EachProperty, Executable, Factory, Parameter, Prototype } from "java:io.micronaut.context.annotation";
import { OneObject } from "java:io.micronaut.context.typescript";
import { Order } from "java:io.micronaut.core.annotation";
import { PostConstruct, PreDestroy } from "java:jakarta.annotation";
import { Inject, Singleton } from "java:jakarta.inject";
import type { Recorder } from "java:io.micronaut.typescript.annotation.processing.test.fixture";
import { annotation, provided } from "micronaut";
import type { int } from "micronaut";
'''

    // an annotation that binds interceptors of both lifecycle events, and of what else is named
    private static String tracked(String others = "") {
        return IMPORTS + """
export const Tracked = annotation(InterceptorBinding({ kind: InterceptorKind.POST_CONSTRUCT }), InterceptorBinding({ kind: InterceptorKind.PRE_DESTROY })$others);
"""
    }

    private static final String BOTH = '''
@InterceptorBinding({ value: Tracked, kind: InterceptorKind.POST_CONSTRUCT })
@InterceptorBinding({ value: Tracked, kind: InterceptorKind.PRE_DESTROY })
'''
    private static final String EVERY_KIND = BOTH + '''
@InterceptorBinding({ value: Tracked, kind: InterceptorKind.AROUND })
@InterceptorBinding({ value: Tracked, kind: InterceptorKind.AROUND_CONSTRUCT })
'''

    // an interceptor that is created for each bean it intercepts, and says so
    private static final String PER_TARGET = EVERY_KIND + '''
@Prototype
@OneObject
export class PerTarget implements Interceptor.Required<any, any> {
    private readonly id: number;

    constructor(private readonly recorder: Recorder) {
        this.id = recorder.next();
    }

    intercept(context: InvocationContext<any, any>): any {
        this.recorder.record(this.id + ":" + context.getKind().name());
        return context.proceed();
    }

    @PreDestroy
    end(): void {
        this.recorder.record(this.id + ":destroyed");
    }
}
'''

    private static final String BEAN = '''
export class MyBean {
    @Inject
    private recorder!: Recorder;

    @PostConstruct
    init(): void {
        this.recorder.record("init");
    }

    work(): string {
        this.recorder.record("work");
        return "done";
    }

    @PreDestroy
    close(): void {
        this.recorder.record("close");
    }
}
'''

    private final Recorder recorder = new Recorder()

    private List<String> recorded() {
        return recorder.recorded().collect { it.replaceAll(/ on .*/, "") }
    }

    private ApplicationContext contextOf(String source, Map<String, Object> properties = [:]) {
        ApplicationContext context = buildContext(source, properties)
        context.registerSingleton(Recorder, recorder)
        return context
    }

    private static Class<?> type(ApplicationContext context, String name) {
        return context.classLoader.loadClass("app." + name)
    }

    void "the interceptors of both events run in their order, then the methods of the class it extends and its own"() {
        given:
        ApplicationContext context = contextOf(tracked() + ["Airborne": 10, "SuperDestruction": 20, "Destruction": 30].collect { String name, int position -> """
@Singleton
@Order($position)
$BOTH
export class $name implements MethodInterceptor.Required<any, any> {
    @Inject
    private recorder!: Recorder;

    intercept(context: MethodInvocationContext<any, any>): any {
        this.recorder.record("$name");
        return context.proceed();
    }
}
""" }.join("") + '''
export class Weapon {
    @Inject
    protected recorder!: Recorder;

    @PostConstruct
    postConstructWeapon(): void {
        this.recorder.record("Weapon");
    }

    @PreDestroy
    preDestroyWeapon(): void {
        this.recorder.record("Weapon");
    }
}

@Singleton
@OneObject
@Tracked
export class Rocket extends Weapon {
    @PostConstruct
    postConstruct(): void {
        this.recorder.record("Rocket");
    }

    @PreDestroy
    preDestroy(): void {
        this.recorder.record("Rocket");
    }
}
''')

        when:
        def rocket = context.getBean(type(context, "Rocket"))

        then:
        recorded() == ["Airborne", "SuperDestruction", "Destruction", "Weapon", "Rocket"]

        when:
        context.destroyBean(rocket)

        then:
        recorded().drop(5) == ["Airborne", "SuperDestruction", "Destruction", "Weapon", "Rocket"]

        cleanup:
        context.close()
    }

    void "interceptors run in their order in every phase, and only where they are bound: #what"() {
        given:
        ApplicationContext context = contextOf(tracked(others) + ["third": 30, "first": 10, "second": 20].collect { String name, int position -> """
${name == 'third' ? '@Singleton' : '@Prototype'}
$EVERY_KIND
export class Interceptor_$name implements Interceptor.Required<any, any> {
    @Inject
    private recorder!: Recorder;

    intercept(context: InvocationContext<any, any>): any {
        this.recorder.record(context.getKind().name() + ":$name");
        return context.proceed();
    }

    getOrder(): int {
        return $position;
    }
}
""" }.join("") + """
export const Other = annotation(InterceptorBinding({ kind: InterceptorKind.POST_CONSTRUCT }));

@Singleton
@InterceptorBinding({ value: Tracked, kind: InterceptorKind.PRE_DESTROY })
export class OnlyDestroyed implements MethodInterceptor.Required<any, any> {
    @Inject
    private recorder!: Recorder;

    intercept(context: MethodInvocationContext<any, any>): any {
        this.recorder.record(context.getKind().name() + ":only");
        return context.proceed();
    }

    getOrder(): int {
        return 40;
    }
}

@Singleton
$BOTH
export class Constructing implements ConstructorInterceptor.Required<any> {
    @Inject
    private recorder!: Recorder;

    intercept(context: ConstructorInvocationContext<any>): any {
        this.recorder.record("never");
        return context.proceed();
    }
}

@Singleton
@Other
export class OtherBean {
    @PostConstruct
    init(): void {
    }
}

@Singleton
@OneObject
@Tracked
$BEAN
""")
        List<String> order = ["first", "second", "third"]

        when:
        context.getBean(type(context, "OtherBean"))

        then:
        recorded() == []

        when:
        def bean = context.getBean(type(context, "MyBean"))
        bean.work()
        context.stop()
        Map<String, List<String>> phases = recorded().findAll { it.contains(":") }.groupBy { it.substring(0, it.indexOf(":")) }

        then:
        (bean instanceof Intercepted) == others.contains("Around")
        phases.POST_CONSTRUCT == order.collect { "POST_CONSTRUCT:" + it }
        phases.PRE_DESTROY == (order + ["only"]).collect { "PRE_DESTROY:" + it }
        phases.AROUND == (others.contains("Around") ? order.collect { "AROUND:" + it } : null)
        phases.AROUND_CONSTRUCT == (others.contains("AroundConstruct") ? order.collect { "AROUND_CONSTRUCT:" + it } : null)
        recorded().findAll { !it.contains(":") } == ["init", "work", "close"]

        cleanup:
        context?.close()

        where:
        what                   | others
        "without a proxy"      | ""
        "a proxy"              | ", Around, AroundConstruct"
        "a proxy of a target"  | ", Around({ proxyTarget: true })"
    }

    void "an event is intercepted once, and the definition has the methods it runs: #what"() {
        given:
        java('''
package capturing;

import io.micronaut.aop.*;
import java.lang.annotation.*;

@Retention(RetentionPolicy.RUNTIME)
@InterceptorBinding(kind = InterceptorKind.POST_CONSTRUCT)
@InterceptorBinding(kind = InterceptorKind.PRE_DESTROY)
public @interface Captured {
}
''', '''
package capturing;

import io.micronaut.aop.*;
import io.micronaut.inject.ExecutableMethod;
import jakarta.inject.Singleton;
import java.lang.reflect.Method;
import java.util.*;

@Singleton
@InterceptorBinding(value = Captured.class, kind = InterceptorKind.POST_CONSTRUCT)
@InterceptorBinding(value = Captured.class, kind = InterceptorKind.PRE_DESTROY)
public class CapturingInterceptor implements MethodInterceptor<Object, Object> {
    public final List<String> names = new ArrayList<>();
    public final List<Integer> parameters = new ArrayList<>();
    public final List<Method> targets = new ArrayList<>();
    public Object proceeded;

    @Override
    public Object intercept(MethodInvocationContext<Object, Object> context) {
        ExecutableMethod<Object, ?> method = context.getExecutableMethod();
        names.add(method.getMethodName());
        parameters.add(context.getParameterValues().length);
        targets.add(method.hasTargetMethod() ? method.getTargetMethod() : null);
        proceeded = context.proceed();
        return proceeded;
    }
}
''')
        ApplicationContext context = contextOf(IMPORTS + """
import { Captured } from "java:capturing";

@Singleton
export class Dependency {
    name(): string {
        return "dependency";
    }
}

export class Base {
    @Inject
    protected recorder!: Recorder;

    $base
}

@Singleton
@OneObject
@Captured
export class MyBean extends Base {
    $own

    @Executable
    work(): string {
        return "done";
    }
}
""")
        def interceptor = context.getBean(context.classLoader.loadClass("capturing.CapturingInterceptor"))
        BeanDefinition definition = getBeanDefinition(context, "app.MyBean")

        when:
        def bean = context.getBean(type(context, "MyBean"))

        then: "the event is named by the method the class declares, the one of the class it extends otherwise"
        interceptor.names.size() == 1
        !after || interceptor.names == [after.last()]
        interceptor.parameters == [0]
        interceptor.targets*.name == [after ? after.last() : null]
        interceptor.proceeded.is(bean)
        recorded() == after.collect { it }

        and: "the methods are not executable ones of the bean"
        definition.executableMethods*.methodName == ["work"]
        definition.postConstructExecutableMethods*.methodName == after
        definition.preDestroyExecutableMethods*.methodName == before
        definition.postConstructMethods*.name == after
        definition.preDestroyMethods*.name == before
        definition.postConstructExecutableMethods.every { it.hasAnnotation("jakarta.annotation.PostConstruct") }

        when:
        context.destroyBean(bean)

        then:
        interceptor.names.size() == 2
        interceptor.targets[1]?.name == (before ? before.last() : null)
        recorded().drop(after.size()) == before

        cleanup:
        context.close()

        where:
        what                           | after                  | before                   | base                                                                 | own
        "both, of the class"           | ["init"]               | ["close"]                | ""                                                                   | '@PostConstruct init(): void { this.recorder.record("init"); } @PreDestroy close(): void { this.recorder.record("close"); }'
        "private ones"                 | ["init"]               | ["close"]                | ""                                                                   | '@PostConstruct private init(): void { this.recorder.record("init"); } @PreDestroy private close(): void { this.recorder.record("close"); }'
        "of the class it extends too"  | ["baseInit", "init"]   | ["baseClose", "close"]   | '@PostConstruct baseInit(): void { this.recorder.record("baseInit"); } @PreDestroy baseClose(): void { this.recorder.record("baseClose"); }' | '@PostConstruct init(): void { this.recorder.record("init"); } @PreDestroy close(): void { this.recorder.record("close"); }'
        "with an injected parameter"   | ["init"]               | []                       | ""                                                                   | '@PostConstruct init(dependency: Dependency): void { this.recorder.record(dependency.name() === "dependency" ? "init" : "wrong"); }'
        "none"                         | []                     | []                       | ""                                                                   | ""
        "only one before destruction"  | []                     | ["close"]                | ""                                                                   | '@PreDestroy close(): void { this.recorder.record("close"); }'
    }

    void "an interceptor that does not proceed keeps the methods of the event from running, and the interceptors are destroyed all the same"() {
        given:
        ApplicationContext context = contextOf(tracked() + """
@Prototype
@OneObject
$BOTH
export class Stopping implements MethodInterceptor.Required<any, any> {
    @Inject
    private recorder!: Recorder;

    intercept(context: MethodInvocationContext<any, any>): any {
        this.recorder.record(context.getKind().name());
        return context.getTarget();
    }

    @PreDestroy
    end(): void {
        this.recorder.record("destroyed");
    }
}

@Singleton
@OneObject
@Tracked
$BEAN
""")

        when:
        def bean = context.getBean(type(context, "MyBean"))

        then:
        recorded() == ["POST_CONSTRUCT"]
        bean.work() == "done"

        when:
        context.destroyBean(bean)

        then:
        recorded().drop(1) == ["work", "PRE_DESTROY", "destroyed"]

        cleanup:
        context.close()
    }

    void "a method after injection that fails fails the bean, and its interceptor is destroyed: #what"() {
        given:
        ApplicationContext context = contextOf(tracked(", AroundConstruct") + PER_TARGET + """
@Singleton
@OneObject
@Tracked
export class MyBean {
    $source
}
""")

        when:
        context.getBean(type(context, "MyBean"))

        then:
        def e = thrown(BeanCreationException)
        e.message.contains("cannot start") || e.cause.message.contains("cannot start")
        recorded().last() == "1:destroyed"
        recorded().count("1:destroyed") == 1

        cleanup:
        context.close()

        where:
        what              | source
        "the method"      | '@PostConstruct init(): void { throw new RangeError("cannot start"); }'
        "an async method" | '@PostConstruct async init(): Promise<void> { await Promise.resolve(); throw new RangeError("cannot start"); }'
        "the constructor" | 'constructor() { throw new RangeError("cannot start"); }'
    }

    @PendingFeature(reason = "The methods of the class run on the objects of the event loops when the advice is done, as the bean has no loops before")
    void "an interceptor sees that a method after injection failed"() {
        given:
        ApplicationContext context = contextOf(tracked() + '''
@Singleton
@InterceptorBinding({ value: Tracked, kind: InterceptorKind.POST_CONSTRUCT })
export class Catching implements MethodInterceptor.Required<any, any> {
    @Inject
    private recorder!: Recorder;

    intercept(context: MethodInvocationContext<any, any>): any {
        try {
            return context.proceed();
        } catch (e) {
            this.recorder.record("failed");
            throw e;
        }
    }
}

@Singleton
@OneObject
@Tracked
export class MyBean {
    @PostConstruct
    init(): void {
        throw new RangeError("cannot start");
    }
}
''')

        when:
        context.getBean(type(context, "MyBean"))

        then:
        thrown(BeanCreationException)
        recorded() == ["failed"]

        cleanup:
        context.close()
    }

    void "a prototype interceptor is one for each bean, for every phase, and is destroyed with it: #what"() {
        given:
        ApplicationContext context = contextOf(tracked(others) + PER_TARGET + """
$scope
@OneObject
@Tracked
$BEAN

@Singleton
@OneObject
export class Consumer {
    constructor(private readonly bean: MyBean, private readonly other: MyBean) {
    }

    work(): string {
        return this.bean.work();
    }
}
""")
        Closure<List<String>> of = { int id -> recorded().findAll { it.startsWith(id + ":") }*.substring((id + ":").length()) }
        List<String> created = (others.contains("AroundConstruct") ? ["AROUND_CONSTRUCT"] : []) + ["POST_CONSTRUCT"]

        when:
        def registration = context.getBeanRegistration(type(context, "MyBean"), null)

        then:
        of(1) == created
        of(2) == []

        when:
        registration.bean.work()
        context.destroyBean(registration)

        then:
        of(1) == created + (others.contains("Around") && !others.startsWith(", AroundConstruct") ? ["AROUND"] : []) + ["PRE_DESTROY", "destroyed"]
        recorded().findAll { !it.contains(":") } == ["init", "work", "close"]

        when: "a bean is injected with two of them"
        def consumer = context.getBean(type(context, "Consumer"))

        then: "each has its own, unless it is one bean"
        of(2) == created
        of(3) == (scope == "@Prototype" ? created : [])
        consumer.work() == "done"

        when:
        context.close()

        then:
        of(2).last() == "destroyed"
        scope != "@Prototype" || of(3).last() == "destroyed"

        where:
        what                                  | scope        | others
        "a singleton without a proxy"         | "@Singleton" | ""
        "a prototype without a proxy"         | "@Prototype" | ", AroundConstruct"
        "a singleton with a proxy"            | "@Singleton" | ", Around, AroundConstruct"
        "a prototype with a proxy"            | "@Prototype" | ", Around, AroundConstruct"
    }

    void "a prototype interceptor is bound by the lifecycle annotation alone beside other advice, and a bean created with arguments has its own"() {
        given:
        ApplicationContext context = contextOf(tracked() + PER_TARGET + """
export const Logged = annotation(Around);

@Singleton
@InterceptorBean(Logged)
export class LoggedInterceptor implements MethodInterceptor.Required<any, any> {
    @Inject
    private recorder!: Recorder;

    intercept(context: MethodInvocationContext<any, any>): any {
        this.recorder.record("logged " + context.getMethodName());
        return context.proceed();
    }
}

@Prototype
@OneObject
@Logged
@Tracked
export class MyBean {
    @Inject
    private recorder!: Recorder;

    constructor(@Parameter private readonly name: string) {
    }

    @PostConstruct
    init(): void {
        this.recorder.record("init " + this.name);
    }

    work(): string {
        return this.name;
    }
}

export class Product {
    work(): string {
        return "product";
    }
}

@Factory
export class Products {
    @Singleton
    @Tracked
    product(): Product {
        return new Product();
    }
}
""")

        when:
        def bean = context.createBean(type(context, "MyBean"), [name: "one"])

        then:
        bean.work() == "one"
        recorded() == ["1:POST_CONSTRUCT", "init one", "logged work"]

        when: "a factory makes a bean with it"
        def product = context.getBean(type(context, "Product"))

        then:
        product.work() == "product"
        recorded().drop(3) == ["2:POST_CONSTRUCT"]

        when:
        context.destroyBean(type(context, "Product"))

        then:
        recorded().drop(4) == ["2:PRE_DESTROY", "2:destroyed"]

        cleanup:
        context.close()
    }

    void "an interceptor is told the bean it is created for: #what"() {
        given:
        ApplicationContext context = contextOf(IMPORTS + """
export const Labelled = annotation(Around$around);
export const Introduced = annotation(Introduction);

@EachProperty("channels")
export class ChannelConfiguration {
    sender = "";

    constructor(@Parameter readonly name: string) {
    }
}

@Prototype
@InterceptorBean(Labelled)
export class LabelInterceptor implements MethodInterceptor.Required<any, string> {
    private readonly label: string;

    constructor(target: InterceptionTarget) {
        this.label = target.definition().getName().substring(4) + target.definition().getDeclaredQualifier();
    }

    intercept(context: MethodInvocationContext<any, string>): string {
        return "[" + this.label + "] " + context.proceed();
    }
}

@Singleton
@InterceptorBean(Introduced)
export class Introducer implements MethodInterceptor.Required<any, any> {
    intercept(context: MethodInvocationContext<any, any>): any {
        return "introduced";
    }
}

@EachBean(ChannelConfiguration)
@Labelled
export class Channel {
    constructor(private readonly configuration: ChannelConfiguration) {
    }

    send(): string {
        return this.configuration.sender;
    }
}

@Singleton
@Labelled
export class Single {
    send(): string {
        return "single";
    }
}

@Prototype
@Labelled
export class Parametrized {
    constructor(@Parameter private readonly name: string) {
    }

    send(): string {
        return this.name;
    }
}
""", ["channels.sms.sender": "Fred", "channels.email.sender": "Bob"])

        expect:
        context.getBean(type(context, "Channel"), Qualifiers.byName("sms")).send() =~ /\[.*Channel.*@Named\('sms'\)\] Fred/
        context.getBean(type(context, "Channel"), Qualifiers.byName("email")).send() =~ /\[.*Channel.*@Named\('email'\)\] Bob/
        context.getBean(type(context, "Single")).send() =~ /\[.*Single.*\] single/
        around || context.createBean(type(context, "Parametrized"), [name: "created"]).send() =~ /\[.*Parametrized.*\] created/

        cleanup:
        context.close()

        where:
        what                             | around
        "a proxy that is the bean"       | ""
        "a target with its interceptors" | "({ proxyTarget: true, lazyInterceptorsPerTarget: true })"
    }
}

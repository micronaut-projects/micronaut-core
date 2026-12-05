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
import io.micronaut.typescript.annotation.processing.test.fixture.Recorder
import spock.lang.PendingFeature

/**
 * The methods of a TypeScript class that advice runs around, and those it does not, whatever their visibility.
 */
class AdvisedMethodSpec extends AbstractTypeScriptTypeElementSpec {

    private static final String IMPORTS = '''
import { Around, InterceptorBean } from "java:io.micronaut.aop";
import type { InvocationContext, MethodInterceptor, MethodInvocationContext } from "java:io.micronaut.aop";
import { Executable } from "java:io.micronaut.context.annotation";
import { OneObject } from "java:io.micronaut.context.typescript";
import { Inject, Singleton } from "java:jakarta.inject";
import type { Recorder } from "java:io.micronaut.typescript.annotation.processing.test.fixture";
import { annotation } from "micronaut";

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

    private List<String> recorded() {
        return recorder.recorded().collect { it.replaceAll(/ on .*/, "") }
    }

    private ApplicationContext contextOf(String source, Map<String, Object> properties = [:]) {
        ApplicationContext context = buildContext(source, properties)
        context.registerSingleton(Recorder, recorder)
        return context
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

    // Java runs advice around a protected method, which the Java type of a class of TypeScript has only where it
    // overrides one of a Java class: the build says so, where the advice would otherwise silently not run
    void "advice on a protected method that Java has no method for is refused, as is a route"() {
        expect:
        buildErrors("test", TX + '''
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
''').any { it.contains("The method [hidden] of the class [test.MyBean] is protected, and Java has no method for it") && it.contains("Declare the method public") }

        and:
        buildErrors("test", '''
import { Controller, Get } from "java:io.micronaut.http.annotation";

@Controller("/hidden")
export class HiddenController {
    @Get
    protected index(): string {
        return "hidden";
    }
}
''').any { it.contains("The method [index] of the class [test.HiddenController] is protected") }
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

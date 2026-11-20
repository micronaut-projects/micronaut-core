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
import io.micronaut.context.ApplicationContextBuilder
import io.micronaut.context.env.PropertySource
import io.micronaut.runtime.context.scope.refresh.RefreshEvent
import io.micronaut.typescript.annotation.processing.test.fixture.Recorder
import spock.util.concurrent.PollingConditions

import java.util.concurrent.TimeUnit

/**
 * What the framework does to a bean because of an annotation, for a bean written in TypeScript: events, schedules
 * and advice around a method.
 */
class FrameworkSpec extends AbstractTypeScriptTypeElementSpec {

    private static final String SOURCE = '''\
import { Singleton } from "java:jakarta.inject";
import { EventListener } from "java:io.micronaut.runtime.event.annotation";
import { Scheduled } from "java:io.micronaut.scheduling.annotation";
import { Retryable } from "java:io.micronaut.retry.annotation";
import { EveryLoop } from "java:io.micronaut.context.typescript";
import type { StartupEvent } from "java:io.micronaut.context.event";
import type { Recorder } from "java:io.micronaut.typescript.annotation.processing.test.fixture";
import type { int } from "micronaut";

@Singleton
export class Lifecycle {
    constructor(private readonly recorder: Recorder) {
    }

    @EventListener
    onStartup(event: StartupEvent): void {
        this.recorder.record("started");
    }

    @EventListener
    @EveryLoop
    onStartupEverywhere(event: StartupEvent): void {
        this.recorder.record("warmed");
    }

    @Scheduled({ fixedDelay: "20ms" })
    tick(): void {
        this.recorder.record("tick");
    }
}

@Singleton
export class Flaky {
    constructor(private readonly recorder: Recorder) {
    }

    @Retryable({ attempts: "4", delay: "1ms" })
    fetch(): int {
        const attempt = this.recorder.next();
        if (attempt < 3) {
            throw new Error(`attempt ${attempt} failed`);
        }
        return attempt;
    }
}
'''

    void "advice written in TypeScript runs around a method written in TypeScript"() {
        given:
        ApplicationContext context = buildContext('''\
import { Singleton } from "java:jakarta.inject";
import { Around, InterceptorBean } from "java:io.micronaut.aop";
import type { MethodInterceptor, MethodInvocationContext } from "java:io.micronaut.aop";
import type { Recorder } from "java:io.micronaut.typescript.annotation.processing.test.fixture";
import { annotation } from "micronaut";

export const Logged = annotation(Around);

@Singleton
@InterceptorBean(Logged)
export class LoggedInterceptor implements MethodInterceptor.Required<any, any> {
    constructor(private readonly recorder: Recorder) {
    }

    intercept(context: MethodInvocationContext<any, any>): any {
        this.recorder.record(`before ${context.getMethodName()}`);
        const result = context.proceed();
        this.recorder.record(`after ${context.getMethodName()}`);
        return `[${result}]`;
    }
}

@Singleton
export class Greeter {
    @Logged
    greet(name: string): string {
        return `Hello ${name}`;
    }

    plain(name: string): string {
        return `Hi ${name}`;
    }
}

@Singleton
@Logged
export class Polite {
    welcome(name: string): string {
        return `Welcome ${name}`;
    }

    twice(name: string): string {
        return this.welcome(name) + " and again";
    }
}

@Singleton
export class Host {
    constructor(private readonly greeter: Greeter, private readonly polite: Polite) {
    }

    meet(name: string): string {
        return [this.greeter.greet(name), this.greeter.plain(name), this.polite.welcome(name)].join(" ");
    }
}
''')
        def greeter = getBean(context, "app.Greeter")

        expect: "the interceptor ran around the method, and changed what it returned"
        greeter.greet("Fred") == "[Hello Fred]"
        recorder.recorded().collect { it.substring(0, it.indexOf(" on ")) } == ["before greet", "after greet"]

        and: "on one event loop: what the interceptor proceeds to does not change threads"
        recorder.recorded().collect { it.substring(it.indexOf(" on ")) }.toSet().size() == 1

        and: "a method without the annotation is called as it is"
        greeter.plain("Fred") == "Hi Fred"

        and: "an annotation on the class applies to its methods"
        getBean(context, "app.Polite").welcome("Fred") == "[Welcome Fred]"

        and: "a call that another TypeScript class makes is advised as one that Java makes"
        getBean(context, "app.Host").meet("Fred") == "[Hello Fred] Hi Fred [Welcome Fred]"

        and: "and so is a call the class makes to itself, as in Java"
        getBean(context, "app.Polite").twice("Fred") == "[[Welcome Fred] and again]"

        cleanup:
        context?.close()
    }

    void "configuration reaches a bean written in TypeScript"() {
        given:
        ApplicationContext context = buildContext('''\
import { Singleton } from "java:jakarta.inject";
import { ConfigurationProperties, Property, Requires, Value } from "java:io.micronaut.context.annotation";
import type { int } from "micronaut";

@ConfigurationProperties("shop")
export class ShopConfiguration {
    name: string = "unnamed";
    limit: int = 10;
    tags: string[] = [];
}

@Singleton
export class Shop {
    constructor(private readonly configuration: ShopConfiguration,
                @Value("${shop.currency:EUR}") private readonly currency: string,
                @Property({ name: "shop.limit" }) private readonly limit: int) {
    }

    describe(): string {
        return `${this.configuration.name} ${this.configuration.limit} ${this.configuration.tags.join("+")} ${this.currency} ${this.limit}`;
    }
}

@Singleton
@Requires({ property: "shop.audit", value: "true" })
export class Audit {
}
''', ["shop.name": "Corner", "shop.limit": 25, "shop.tags": ["open", "late"]])

        expect: "values and properties are injected, and a configuration class is bound"
        getBean(context, "app.Shop").describe() == "Corner 25 open+late EUR 25"

        and: "a bean whose requirement is not met is not there"
        !context.containsBean(context.classLoader.loadClass("app.Audit"))

        cleanup:
        context?.close()
    }

    void "a class the configuration is bound to is one object on a loop, and follows the configuration"() {
        given:
        ApplicationContext context = buildContext('''\
import { Inject, Singleton } from "java:jakarta.inject";
import { ConfigurationProperties } from "java:io.micronaut.context.annotation";
import type { int } from "micronaut";

@ConfigurationProperties("shop")
export class ShopConfiguration {
    name: string = "unnamed";
    limit: int = 10;
    tags: string[] = [];

    label(): string {
        return `${this.name} (${this.limit})`;
    }
}

@Singleton
export class Front {
    constructor(private readonly configuration: ShopConfiguration) {
    }

    sign(): string {
        return this.configuration.label();
    }

    same(other: ShopConfiguration): boolean {
        return other === this.configuration;
    }
}

@Singleton
export class Back {
    @Inject
    private configuration!: ShopConfiguration;

    @Inject
    private front!: Front;

    sign(): string {
        return `${this.configuration.tags.join("+")} ${this.configuration.label()}`;
    }

    shared(): boolean {
        return this.front.same(this.configuration);
    }
}
''', ["shop.name": "Corner", "shop.limit": 25, "shop.tags": ["open"]])
        def front = getBean(context, "app.Front")
        def back = getBean(context, "app.Back")
        def loops = eventLoops(context).loops()
        Closure<List> signs = { loops.collect { loop -> loop.submit { [front.sign(), back.sign()] }.get(5, TimeUnit.SECONDS) }.unique() }

        expect: "the two classes hold the same object of the class, which has its methods"
        signs() == [["Corner (25)", "open Corner (25)"]]
        loops.collect { loop -> loop.submit { back.shared() }.get(5, TimeUnit.SECONDS) } == [true, true]

        when: "the configuration changes and Micronaut binds the class again"
        context.environment.addPropertySource(PropertySource.of("later", ["shop.name": "Market", "shop.limit": 40, "shop.tags": ["open", "late"]]))
        context.environment.refresh()
        def configuration = context.getBean(context.classLoader.loadClass("app.ShopConfiguration"))
        context.refreshBean(context.findBeanRegistration(configuration).get())

        then: "the class that took it in its constructor and the one that has it injected both see it"
        signs() == [["Market (40)", "open+late Market (40)"]]

        cleanup:
        context?.close()
    }

    void "a refresh of a running application reaches the configuration a TypeScript class holds"() {
        given:
        ApplicationContext context = buildContext('''\
import { Singleton } from "java:jakarta.inject";
import { ConfigurationProperties } from "java:io.micronaut.context.annotation";
import type { int } from "micronaut";

@ConfigurationProperties("shop")
export class ShopConfiguration {
    name: string = "unnamed";
    limit: int = 10;
}

@Singleton
export class Front {
    constructor(private readonly configuration: ShopConfiguration) {
    }

    sign(): string {
        return `${this.configuration.name} (${this.configuration.limit})`;
    }
}
''', ["micronaut.server.port": -1, "micronaut.netty.event-loops.default.num-threads": 2, "shop.name": "Corner", "shop.limit": 25], true)
        def front = getBean(context, "app.Front")
        def loops = eventLoops(context).loops()
        Closure<List> signs = { loops.collect { loop -> loop.submit { front.sign() }.get(5, TimeUnit.SECONDS) }.unique() }

        expect:
        signs() == ["Corner (25)"]

        when: "the configuration changes and the application is told to refresh, as its refresh endpoint tells it"
        context.environment.addPropertySource(PropertySource.of("later", ["shop.name": "Market", "shop.limit": 40]))
        context.environment.refresh()
        context.publishEvent(new RefreshEvent(["shop.name": "Market", "shop.limit": 40]))

        then: "every loop sees it in the object it has held since it was created"
        new PollingConditions(timeout: 5).eventually {
            assert signs() == ["Market (40)"]
        }

        cleanup:
        context?.close()
    }

    void "a class that is bound once for each name is one object for each on a loop"() {
        given:
        ApplicationContext context = buildContext('''\
import { Named, Singleton } from "java:jakarta.inject";
import { EachProperty, Parameter } from "java:io.micronaut.context.annotation";

@EachProperty("branches")
export class Branch {
    city: string = "nowhere";

    constructor(@Parameter readonly name: string) {
    }

    label(): string {
        return `${this.name} in ${this.city}`;
    }
}

@Singleton
export class Branches {
    constructor(private readonly all: Branch[], @Named("north") private readonly north: Branch) {
    }

    labels(): string {
        return this.all.map(branch => branch.label()).sort().join(", ");
    }

    northIsOneOfThem(): boolean {
        return this.all.includes(this.north);
    }
}
''', ["branches.north.city": "Oslo", "branches.south.city": "Rome"])
        def branches = getBean(context, "app.Branches")
        def loops = eventLoops(context).loops()

        expect: "each is bound, and the one asked for by name is the object the list has"
        loops.collect { loop -> loop.submit { [branches.labels(), branches.northIsOneOfThem()] }.get(5, TimeUnit.SECONDS) }.unique() == [["north in Oslo, south in Rome", true]]

        when: "the configuration of one changes"
        context.environment.addPropertySource(PropertySource.of("later", ["branches.north.city": "Bergen"]))
        context.environment.refresh()
        def north = context.getBean(context.classLoader.loadClass("app.Branch"), io.micronaut.inject.qualifiers.Qualifiers.byName("north"))
        context.refreshBean(context.findBeanRegistration(north).get())

        then:
        loops.collect { loop -> loop.submit { branches.labels() }.get(5, TimeUnit.SECONDS) }.unique() == ["north in Bergen, south in Rome"]

        cleanup:
        context?.close()
    }

    void "the constructor of a configuration class declares its properties unless it is given only @Parameter values"() {
        when:
        def byName = buildBeanDefinition("app", "Pool", '''\
import { EachProperty, Parameter } from "java:io.micronaut.context.annotation";

@EachProperty("pools")
export class Pool {
    url: string | null = null;

    constructor(@Parameter readonly name: string) {
    }
}
''')
        def byProperties = buildBeanDefinition("app", "Limits", '''\
import { ConfigurationProperties } from "java:io.micronaut.context.annotation";
import type { int } from "micronaut";

@ConfigurationProperties("limits")
export class Limits {
    constructor(readonly max: int, readonly min: int) {
    }
}
''')

        then: "a constructor of @Parameter values injects them, so a refresh binds the object again in place, as in Java"
        !byName.constructor.annotationMetadata.hasAnnotation("io.micronaut.context.annotation.ConfigurationInject")
        byProperties.constructor.annotationMetadata.hasAnnotation("io.micronaut.context.annotation.ConfigurationInject")
    }

    // the Java bean the TypeScript beans are given, which has to be there before the application starts
    private final Recorder recorder = new Recorder()

    @Override
    protected void configureContext(ApplicationContextBuilder contextBuilder) {
        super.configureContext(contextBuilder)
        contextBuilder.singletons(recorder)
    }

    void "events, schedules and advice reach a bean written in TypeScript"() {
        given:
        ApplicationContext context = buildContext(SOURCE, ["micronaut.server.port": -1, "micronaut.netty.event-loops.default.num-threads": 2], true)

        expect: "the listener ran once when the application started, whichever loop it ran on"
        new PollingConditions(timeout: 5).eventually {
            assert recorder.recorded().findAll { it.startsWith("started") }.size() == 1
        }

        and: "a listener marked for every loop ran once on each"
        new PollingConditions(timeout: 5).eventually {
            assert recorder.recorded().findAll { it.startsWith("warmed") }.size() == 2
        }
        recorder.recorded().findAll { it.startsWith("warmed") }.toSet().size() == 2

        and: "the schedule runs, each time once, and is carried from the scheduler's thread to an event loop"
        new PollingConditions(timeout: 5).eventually {
            assert recorder.recorded().findAll { it.startsWith("tick") }.size() >= 3
        }
        recorder.recorded().every { it.contains(" on default-nioEventLoopGroup") }

        and: "a method the framework retries is retried"
        getBean(context, "app.Flaky").fetch() == 3

        cleanup:
        context?.close()
    }
}

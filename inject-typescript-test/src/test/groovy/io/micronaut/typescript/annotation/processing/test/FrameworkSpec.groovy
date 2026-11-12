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
import io.micronaut.typescript.annotation.processing.test.fixture.Recorder
import spock.util.concurrent.PollingConditions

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

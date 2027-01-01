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
import io.micronaut.http.netty.channel.EventLoopGroupRegistry

import java.util.concurrent.Callable
import java.util.concurrent.TimeUnit

/**
 * A context that is built without bean events tells no listener of the beans it creates, as the one does that imports
 * the configuration of an application. A bean written in TypeScript has its event loops there all the same.
 */
class ContextWithoutEventsSpec extends AbstractTypeScriptTypeElementSpec {

    private boolean events = false
    private boolean eagerBeans = true
    private Boolean bootstrap = null

    @Override
    protected void configureContext(ApplicationContextBuilder contextBuilder) {
        super.configureContext(contextBuilder)
        contextBuilder.eventsEnabled(events).eagerBeansEnabled(eagerBeans)
        if (bootstrap != null) {
            contextBuilder.bootstrapEnvironment(bootstrap)
        }
    }

    private static final String STATIC = '''
import { Singleton } from "java:jakarta.inject";

export class Names {
    static first(): string {
        return "Ada";
    }
}

@Singleton
export class Caller {
    call(): string {
        return Names.first();
    }
}
'''

    private static final String SOURCE = '''
import { PostConstruct } from "java:jakarta.annotation";
import { Singleton } from "java:jakarta.inject";
import { Supplier } from "java:java.util.function";

@Singleton
export class Tokens {
    private prefix = "none";

    @PostConstruct
    prepare(): void {
        this.prefix = "token";
    }

    next(name: string): string {
        return `${this.prefix}-${name}`;
    }
}

@Singleton
export class TokenSupplier implements Supplier<string> {
    constructor(private readonly tokens: Tokens) {
    }

    get(): string {
        return this.tokens.next("a");
    }

    async later(): Promise<string> {
        return this.tokens.next("b");
    }
}
'''

    void "a bean is called in a context without bean events"() {
        given:
        ApplicationContext context = buildContext(SOURCE)
        def supplier = getBean(context, "app.TokenSupplier")

        expect:
        supplier.get() == "token-a"
        supplier.later().toCompletableFuture().get(10, TimeUnit.SECONDS) == "token-b"

        cleanup:
        context.close()
    }

    void "a bean is called in a context that starts no bean ahead of its use either"() {
        given:
        eagerBeans = false
        ApplicationContext context = buildContext(SOURCE)
        def supplier = getBean(context, "app.TokenSupplier")

        expect:
        supplier.get() == "token-a"
        supplier.later().toCompletableFuture().get(10, TimeUnit.SECONDS) == "token-b"

        cleanup:
        context.close()
    }

    void "a bean is what starts the run time on the only event loop of the server"() {
        given:
        eagerBeans = false
        ApplicationContext context = buildContext(SOURCE, ["micronaut.netty.event-loops.default.num-threads": 1], true)
        def supplier = getBean(context, "app.TokenSupplier")
        def eventLoop = context.getBean(EventLoopGroupRegistry).defaultEventLoopGroup.next()

        expect:
        eventLoop.submit({ supplier.get() } as Callable).get(10, TimeUnit.SECONDS) == "token-a"

        cleanup:
        context.close()
    }

    void "a static method that two applications have is refused, also where neither starts a bean ahead of its use"() {
        given:
        ApplicationContext first = buildContext(STATIC)
        eagerBeans = false
        ApplicationContext second = buildContext(STATIC)
        getBean(first, "app.Caller").call()
        getBean(second, "app.Caller").call()

        when:
        second.classLoader.loadClass("app.Names").first()

        then:
        def e = thrown(IllegalStateException)
        e.message.contains("applications in this JVM run TypeScript")

        cleanup:
        first.close()
        second.close()
    }

    void "a bean reads the configuration of an application in its bootstrap context"() {
        given:
        events = true
        bootstrap = true
        ApplicationContext context = buildContext('''
import { Environment, BootstrapPropertySourceLocator, PropertySource } from "java:io.micronaut.context.env";
import { BootstrapContextCompatible, Value } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";
import { List } from "java:java.util";

export class Setting {
    constructor(readonly name: string, readonly value: string) {
    }

    static of(name: string): Setting {
        return new Setting(name, `${name} from the bootstrap context`);
    }

    text(): string {
        return this.value;
    }
}

@Singleton
@BootstrapContextCompatible
export class Settings {
    async read(name: string): Promise<Setting> {
        return Setting.of(name);
    }
}

@Singleton
@BootstrapContextCompatible
export class SettingsLocator implements BootstrapPropertySourceLocator {
    constructor(private readonly settings: Settings) {
    }

    async findPropertySources(environment: Environment): Promise<List<PropertySource>> {
        const setting = await this.settings.read("greeting");
        return List.of(PropertySource.of("settings", { [setting.name]: setting.value }));
    }
}

@Singleton
export class Greeter {
    constructor(@Value("${greeting}") private readonly greeting: string) {
    }

    greet(): string {
        return this.greeting;
    }

    describe(): string {
        return Setting.of("other").value;
    }
}
''')

        expect:
        context.getRequiredProperty("greeting", String) == "greeting from the bootstrap context"
        getBean(context, "app.Greeter").greet() == "greeting from the bootstrap context"
        getBean(context, "app.Greeter").describe() == "other from the bootstrap context"

        and: "a static method that Java calls runs in the application, and not in the context of its configuration"
        context.classLoader.loadClass("app.Setting").of("static").text() == "static from the bootstrap context"

        cleanup:
        context.close()
    }

    void "each context has its own beans where two of them run"() {
        given:
        ApplicationContext first = buildContext(SOURCE)
        ApplicationContext second = buildContext(SOURCE)

        expect:
        getBean(second, "app.TokenSupplier").get() == "token-a"
        getBean(first, "app.TokenSupplier").get() == "token-a"

        when: "the application of the one ends"
        second.close()

        then:
        getBean(first, "app.Tokens").next("c") == "token-c"

        cleanup:
        first.close()
    }
}

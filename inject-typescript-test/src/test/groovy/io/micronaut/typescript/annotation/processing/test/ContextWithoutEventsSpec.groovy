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

import java.util.concurrent.TimeUnit

/**
 * A context that is built without bean events tells no listener of the beans it creates, as the one does that imports
 * the configuration of an application. A bean written in TypeScript has its event loops there all the same.
 */
class ContextWithoutEventsSpec extends AbstractTypeScriptTypeElementSpec {

    @Override
    protected void configureContext(ApplicationContextBuilder contextBuilder) {
        super.configureContext(contextBuilder)
        contextBuilder.eventsEnabled(false)
    }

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

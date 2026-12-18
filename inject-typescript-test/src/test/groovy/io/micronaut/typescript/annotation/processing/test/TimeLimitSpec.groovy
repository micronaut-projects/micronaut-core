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

import spock.lang.Unroll

/**
 * The build refuses a time limit on a method that answers on the thread it is called on, which a time limit does not
 * interrupt, for a class written in TypeScript as for a Java one: what the TimeLimitVisitorSpec of the retry module
 * asks of Java.
 */
class TimeLimitSpec extends AbstractTypeScriptTypeElementSpec {

    private static final String REFUSED = "A method with a @TimeLimit returns a CompletionStage or a reactive type, or is a function that suspends"

    private static final String IMPORTS = '''
import { Singleton } from "java:jakarta.inject";
import { PostConstruct } from "java:jakarta.annotation";
import { TimeLimit } from "java:io.micronaut.retry.annotation";
import type { int, JavaPublisher } from "micronaut";
import { annotation } from "micronaut";
'''

    @Unroll
    void "a method with a time limit that returns #type does not compile"() {
        expect:
        buildErrors("app", IMPORTS + """
@Singleton
export class Limited {
    @TimeLimit("1s")
    answer(): $type {
        $body
    }
}
""").any { it.contains(REFUSED) }

        where:
        type      | body
        "void"    | ""
        "int"     | "return 1;"
        "boolean" | "return true;"
    }

    void "a method with an annotation that has a time limit and that returns nothing does not compile"() {
        expect:
        buildErrors("app", IMPORTS + """
export const Soon = annotation(TimeLimit({ value: "1s" }));

@Singleton
export class Limited {
    @Soon
    answer(): void {
    }
}
""").any { it.contains(REFUSED) }
    }

    void "the methods of a class with a time limit are checked when they are called"() {
        expect:
        buildErrors("app", IMPORTS + """
@Singleton
@TimeLimit("1s")
export class Limited {
    async answer(): Promise<string> {
        this.prepare();
        return "x";
    }

    private prepare(): void {
    }

    static reset(): void {
    }

    @PostConstruct
    start(): void {
    }
}
""") == []
    }

    @Unroll
    void "a method with a time limit that returns #type compiles"() {
        expect:
        buildErrors("app", IMPORTS + """
@Singleton
export class Limited {
    @TimeLimit("1s")
    $declaration
}
""") == []

        where:
        type          | declaration
        "a promise"   | 'async answer(): Promise<string> { return "x"; }'
        "a string"    | 'answer(): string { return "x"; }'
        "a publisher" | 'answer(): JavaPublisher<string> { return null!; }'
    }
}

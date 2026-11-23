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
import java.nio.charset.StandardCharsets

/**
 * The classes that are written for the evaluated expressions of decorators.
 */
class ExpressionClassSpec extends AbstractTypeScriptTypeElementSpec {

    private static final String NAMED = '''
import { Property, Value } from "java:io.micronaut.context.annotation";
import { Inject, Singleton } from "java:jakarta.inject";
import type { int } from "micronaut";

@Singleton
export class Named {
    @Value("#{ 1 + 1 }")
    first!: int;

    constructor(@Value("#{ 2 + 2 }") second: int) {
    }

    @Inject
    third(ignored: Other, @Value("#{ 3 + 3 }") third: int): void {
    }
}

@Singleton
@Property({ name: "one", value: "#{ 'same' }" })
@Property({ name: "two", value: "#{ 'other' }" })
export class Other {
    @Value("#{ 'same' }")
    NAME!: string;
}
'''

    private static List<String> expressions(ClassLoader classLoader, String prefix) {
        return classLoader.classNames.findAll { String name -> name.startsWith(prefix) }.sort()
    }

    private static boolean hashed(String name, String prefix) {
        return name.startsWith(prefix) && name.substring(prefix.length()) ==~ /[0-9a-fA-F]{16}/
    }

    void "an expression class is named after the class, the element, the annotation and the member"() {
        given:
        String longName = "x" * 250
        ClassLoader classLoader = buildTypeScriptClassLoader("app", NAMED.replace("NAME", longName))
        List<String> names = expressions(classLoader, 'app.$Named$Expr$')
        List<String> others = expressions(classLoader, 'app.$Other$Expr$')

        expect:
        names.size() == 3
        names.any { hashed(it, 'app.$Named$Expr$field$first$Value$value$') }
        names.any { hashed(it, 'app.$Named$Expr$constructor$param0$Value$value$') }
        names.any { hashed(it, 'app.$Named$Expr$method$third$param1$Value$value$') }

        and: "a repeated annotation has a class for each expression, and a name that is too long is cut short"
        others.size() == 3
        others.count { it.startsWith('app.$Other$Expr$type$Property$value$') } == 2
        others.find { it.contains('$field$xxx') }.with {
            it.substring("app.".length()).getBytes(StandardCharsets.UTF_8).length <= 200 && it.substring(it.length() - 17) ==~ /[$][0-9a-fA-F]{16}/
        }
    }

    void "a source compiled again keeps the names of its expression classes"() {
        expect:
        expressions(buildTypeScriptClassLoader("app", NAMED), 'app.$Named$Expr$') == expressions(buildTypeScriptClassLoader("app", NAMED), 'app.$Named$Expr$')
    }

    void "a class that extends one compiled before inherits its expressions"() {
        given:
        ApplicationContext context = buildContext([
            "app/bar.ts": '''
import { Singleton } from "java:jakarta.inject";
import { Foo } from "../lib/foo";

@Singleton
export class Bar extends Foo {
    constructor() {
        super("bar");
    }
}
'''], [
            "lib/foo.ts": '''
import { Value } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";

@Singleton
export class Foo {
    @Value("#{ 'b' }")
    b!: string;

    constructor(@Value("#{ 'a' }") private readonly a: string) {
    }

    all(): string {
        return this.a + " " + this.b;
    }
}
'''], [:])

        expect: "each expression has one class, which the compilation of the superclass wrote"
        expressions(context.classLoader, 'lib.$Foo$Expr$').size() == 2
        expressions(context.classLoader, 'app.').findAll { it.contains('$Expr$') } == []

        and:
        getBean(context, "app.Bar").all() == "bar b"
        context.getBeansOfType(context.classLoader.loadClass("lib.Foo"))*.all().sort() == ["a b", "bar b"]

        cleanup:
        context?.close()
    }
}

package io.micronaut.typescript.annotation.processing.test

import io.micronaut.context.ApplicationContext
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Get
import io.micronaut.inject.BeanDefinition
import io.micronaut.typescript.annotation.processing.test.fixture.StubInterceptor

/**
 * What a TypeScript class has from the Java interfaces it implements: the annotations of the methods it writes, the
 * default methods, and the abstract methods the framework implements for an abstract class.
 */
class JavaSupertypeSpec extends AbstractTypeScriptTypeElementSpec {

    void "a class has the routes of the Java interface it implements, also the one a default method serves"() {
        given:
        String source = '''\
import { Controller } from "java:io.micronaut.http.annotation";
import { GreetingApi } from "java:io.micronaut.typescript.annotation.processing.test.fixture";

@Controller
export class GreetingController implements GreetingApi.Required {
    greet(name: string): string {
        return `Hello ${name}`;
    }
}
'''
        BeanDefinition definition = buildBeanDefinition("app", "GreetingController", source)

        expect:
        definition.executableMethods*.name.sort() == ["greet", "shout"]
        definition.findMethod("greet", String).get().stringValue(Get).get() == "/api/greet/{name}"
        definition.findMethod("shout", String).get().stringValue(Get).get() == "/api/shout/{name}"

        and: "what is put on the class reaches the method it inherits"
        definition.findMethod("shout", String).get().hasStereotype(Controller)

        when:
        ApplicationContext context = buildContext(source)

        then:
        getBean(context, "app.GreetingController").shout("Sam") == "HELLO SAM"

        cleanup:
        context?.close()
    }

    void "a Java interface reaches a class through a TypeScript interface and a TypeScript superclass"() {
        given:
        String source = '''\
import { Singleton } from "java:jakarta.inject";
import { Lookup } from "java:io.micronaut.typescript.annotation.processing.test.fixture";
import type { int } from "micronaut";

export interface Names extends Lookup.Required<string> {
    longest(): string;
}

export class Fixed implements Names {
    find(id: string): string {
        return `name ${id}`;
    }

    size(): int {
        return 2;
    }

    longest(): string {
        return "none";
    }
}

export interface Listed extends Lookup<string> {
}

@Singleton
export class Listed extends Fixed {
    describe(): string {
        return `listed: ${this.summary()}`;
    }
}
'''
        ApplicationContext context = buildContext(source)
        def listed = getBean(context, "app.Listed")

        expect: "Java finds the default method on it"
        listed.summary() == "2 in all, the first is name 0"
        context.getBeanDefinition(listed.getClass()).executableMethods.isEmpty()
        io.micronaut.typescript.annotation.processing.test.fixture.Lookup.isInstance(listed)

        and: "and so does the class itself, which the merged interface lets the compiler accept"
        listed.describe() == "listed: 2 in all, the first is name 0"

        cleanup:
        context.close()
    }

    void "a default method of a Java interface is called from Java and calls the TypeScript methods"() {
        given:
        String source = '''\
import { Singleton } from "java:jakarta.inject";
import { Lookup } from "java:io.micronaut.typescript.annotation.processing.test.fixture";
import type { int } from "micronaut";

@Singleton
export class Names implements Lookup.Required<string> {
    find(id: string): string {
        return `name ${id}`;
    }

    size(): int {
        return 3;
    }
}
'''
        ApplicationContext context = buildContext(source)
        def names = getBean(context, "app.Names")

        expect:
        names.find("1") == "name 1"
        names.size() == 3
        names.summary() == "3 in all, the first is name 0"

        cleanup:
        context.close()
    }

    void "the framework implements the methods of a Java interface an abstract class declares again"() {
        given:
        String source = '''\
import { Lookup, Stub } from "java:io.micronaut.typescript.annotation.processing.test.fixture";
import type { int } from "micronaut";

@Stub
export abstract class Titles implements Lookup.Required<string> {
    abstract find(id: string): string;
    abstract size(): int;

    own(): string {
        return "own " + this.find("7");
    }
}
'''
        ApplicationContext context = buildContext(source)
        context.registerSingleton(new StubInterceptor())
        def titles = getBean(context, "app.Titles")

        expect:
        titles.find("1") == "find[1]"
        titles.size() == 1
        titles.summary() == "1 in all, the first is find[0]"
        titles.own() == "own find[7]"

        cleanup:
        context?.close()
    }

    void "the framework implements the methods of a Java interface the class is merged with"() {
        given:
        String source = '''\
import { Lookup, Stub } from "java:io.micronaut.typescript.annotation.processing.test.fixture";

export interface Titles extends Lookup<string> {
}

@Stub
export abstract class Titles {
    own(): string {
        return "own " + this.find("7") + " of " + this.size() + ": " + this.summary();
    }
}
'''
        ApplicationContext context = buildContext(source)
        context.registerSingleton(new StubInterceptor())
        def titles = getBean(context, "app.Titles")

        expect:
        titles.find("1") == "find[1]"
        titles.size() == 1
        titles.own() == "own find[7] of 1: 1 in all, the first is find[0]"

        cleanup:
        context?.close()
    }
}

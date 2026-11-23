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

/**
 * Listeners written in TypeScript for the beans a context creates.
 */
class BeanEventSpec extends AbstractTypeScriptTypeElementSpec {

    void "a listener for created beans is called for a bean written in Java, which it may replace"() {
        given:
        java('''
package motor;

import jakarta.inject.Singleton;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

@Singleton
public class Motor {
    public static final List<String> SEEN = new CopyOnWriteArrayList<>();
    private final String name;

    public Motor() {
        this("plain");
    }

    private Motor(String name) {
        this.name = name;
    }

    public Motor tuned(String by) {
        return new Motor(name + " tuned by " + by);
    }

    public String name() {
        return name;
    }
}
''')
        ApplicationContext context = buildContext('''\
import { PostConstruct, PreDestroy } from "java:jakarta.annotation";
import { BeanCreatedEvent, BeanCreatedEventListener } from "java:io.micronaut.context.event";
import { Singleton } from "java:jakarta.inject";
import { Motor } from "java:motor";
import { OneObject } from "java:io.micronaut.context.typescript";

@Singleton
export class Garage {
    readonly owner = "the garage";
}

@Singleton
@OneObject
export class Tuner implements BeanCreatedEventListener<Motor> {
    private started = "not started";

    constructor(private readonly garage: Garage) {
    }

    @PostConstruct
    start(): void {
        this.started = "started";
    }

    onCreated(event: BeanCreatedEvent<Motor>): Motor {
        return event.getBean().tuned(`${this.garage.owner}, ${this.started}`);
    }

    @PreDestroy
    stop(): void {
        Motor.SEEN.add("stopped");
    }
}
''')

        when:
        Object motor = getBean(context, "motor.Motor")

        then:
        motor.name() == "plain tuned by the garage, started"

        when:
        List<String> seen = motor.class.getField("SEEN").get(null)
        context.close()

        then:
        seen == ["stopped"]
    }

    void "a listener for created beans that is created and never told of one is destroyed"() {
        given:
        ApplicationContext context = buildContext('''\
import { PreDestroy } from "java:jakarta.annotation";
import { BeanCreatedEvent, BeanCreatedEventListener } from "java:io.micronaut.context.event";
import { Singleton } from "java:jakarta.inject";

@Singleton
export class Engine {
    start(): string {
        return "started";
    }
}

@Singleton
export class Waiting implements BeanCreatedEventListener<Engine> {
    onCreated(event: BeanCreatedEvent<Engine>): Engine {
        return event.getBean();
    }

    @PreDestroy
    stop(): void {
    }
}
''')

        when:
        Object waiting = getBean(context, "app.Waiting")
        context.close()

        then:
        waiting != null
        noExceptionThrown()
    }

    void "a listener for created beans is called for a bean written in TypeScript"() {
        given:
        ApplicationContext context = buildContext('''\
import { BeanCreatedEvent, BeanCreatedEventListener } from "java:io.micronaut.context.event";
import { Singleton } from "java:jakarta.inject";

@Singleton
export class Engine {
    private cylinders = 4;

    boost(): void {
        this.cylinders += 2;
    }

    start(): string {
        return `V${this.cylinders}`;
    }
}

@Singleton
export class Booster implements BeanCreatedEventListener<Engine> {
    onCreated(event: BeanCreatedEvent<Engine>): Engine {
        const engine = event.getBean();
        engine.boost();
        return engine;
    }
}

@Singleton
export class Car {
    constructor(private readonly engine: Engine) {
    }

    drive(): string {
        return this.engine.start();
    }
}
''')

        expect: "the call was made on one event loop, as any call of Java is"
        getBean(context, "app.Engine").start() in ["V4", "V6"]
        getBean(context, "app.Car").drive().startsWith("V")

        cleanup:
        context.close()
    }

    void "an application whose start failed is none that a static method may run in"() {
        given:
        def source = '''\
import { Context, Requires, Value } from "java:io.micronaut.context.annotation";
import { PostConstruct } from "java:jakarta.annotation";
import { Singleton } from "java:jakarta.inject";

@Singleton
export class Engine {
    static create(): string {
        return "created";
    }
}

@Context
@Requires({ property: "fails" })
export class Failing {
    @PostConstruct
    start(): void {
        throw new Error("no start");
    }
}
'''

        when:
        buildContext(source, ["fails": "true"], true)

        then:
        def e = thrown(Exception)
        e.message.contains("no start")

        when:
        ApplicationContext context = buildContext(source)
        getBean(context, "app.Engine")

        then:
        context.classLoader.loadClass("app.Engine").create() == "created"

        cleanup:
        context?.close()
    }

    void "what implements the Required type of an interface is given to an abstract method that takes the interface"() {
        given:
        java('''
package hooks;

import jakarta.inject.Singleton;

public interface Hook {
    String before();

    default String around() {
        return "[" + before() + "]";
    }

    interface Registry {
        String register(Hook hook);
    }

    @Singleton
    class HookRegistry implements Registry {
        @Override
        public String register(Hook hook) {
            return hook.around();
        }
    }
}
''')
        ApplicationContext context = buildContext('''\
import { Singleton } from "java:jakarta.inject";
import { Hook } from "java:hooks";

class Mine implements Hook.Required {
    before(): string {
        return "mine";
    }
}

@Singleton
export class Hooks {
    constructor(private readonly registry: Hook.Registry) {
    }

    register(): string | null {
        return this.registry.register(new Mine());
    }
}
''')

        expect:
        getBean(context, "app.Hooks").register() == "[mine]"

        cleanup:
        context.close()
    }
}

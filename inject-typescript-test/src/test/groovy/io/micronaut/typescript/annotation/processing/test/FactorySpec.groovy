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

import java.util.concurrent.TimeUnit

/**
 * A factory written in TypeScript. Micronaut calls a method of a factory once and keeps what it returns as a bean.
 * A JavaScript object belongs to the event loop that created it, so every loop has the method make its own.
 */
class FactorySpec extends AbstractTypeScriptTypeElementSpec {

    void "what a method of a factory makes has an object on every event loop"() {
        given:
        ApplicationContext context = buildContext('''\
import { Factory } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";
import type { int } from "micronaut";

export interface Engine {
    start(): string;
}

export class V8Engine implements Engine {
    private starts: int = 0;

    constructor(private readonly cylinders: int) {
    }

    start(): string {
        return `V${this.cylinders} started ${++this.starts}`;
    }
}

@Factory
export class EngineFactory {
    private made: int = 0;

    @Singleton
    engine(): Engine {
        this.made++;
        return new V8Engine(8);
    }

    count(): int {
        return this.made;
    }
}

@Singleton
export class Vehicle {
    constructor(private readonly engine: Engine) {
    }

    start(): string {
        return this.engine.start();
    }
}
''', ["micronaut.server.port": -1, "micronaut.netty.event-loops.default.num-threads": 3], true)
        def vehicle = getBean(context, "app.Vehicle")
        def engine = getBean(context, "app.Engine")
        def factory = getBean(context, "app.EngineFactory")
        def loops = eventLoops(context).loops()

        expect: "a bean that is given the engine starts it on every loop"
        loops.collect { loop -> loop.submit { vehicle.start() }.get(5, TimeUnit.SECONDS) } == ["V8 started 1"] * 3

        and: "the engine Java holds is, on each loop, the object the vehicle of that loop has"
        loops.collect { loop -> loop.submit { engine.start() }.get(5, TimeUnit.SECONDS) } == ["V8 started 2"] * 3

        and: "which the factory of that loop made, once"
        loops.collect { loop -> loop.submit { factory.count() }.get(5, TimeUnit.SECONDS) } == [1, 1, 1]

        and: "a thread that is no event loop is answered by a loop in turn"
        engine.start() == "V8 started 3"

        cleanup:
        context.close()
    }

    void "an annotation declared in TypeScript takes its value alone"() {
        given:
        ApplicationContext context = buildContext('''\
import { NonBinding } from "java:io.micronaut.context.annotation";
import { Qualifier, Singleton } from "java:jakarta.inject";
import { annotation } from "micronaut";
import type { int } from "micronaut";

@Qualifier
export class CylindersMembers {
    declare value: int;

    @NonBinding
    description?: string;
}

export const Cylinders = annotation(CylindersMembers);

export interface Engine {
    cylinders(): int;
}

@Singleton
@Cylinders(6)
export class V6Engine implements Engine {
    cylinders(): int {
        return 6;
    }
}

@Singleton
@Cylinders({ value: 8, description: "the big one" })
export class V8Engine implements Engine {
    cylinders(): int {
        return 8;
    }
}

@Singleton
export class Vehicle {
    constructor(@Cylinders(8) private readonly engine: Engine, @Cylinders({ value: 6 }) private readonly spare: Engine) {
    }

    cylinders(): string {
        return this.engine.cylinders() + " and " + this.spare.cylinders();
    }
}
''')

        expect:
        getBean(context, "app.Vehicle").cylinders() == "8 and 6"

        cleanup:
        context.close()
    }

    void "a field of a factory that is marked as a bean makes one"() {
        given:
        ApplicationContext context = buildContext('''\
import { Bean, Factory } from "java:io.micronaut.context.annotation";
import { Named, Singleton } from "java:jakarta.inject";
import type { int } from "micronaut";

@Factory
export class CylinderFactory {
    @Bean
    @Named("V8")
    readonly v8: int = 8;

    @Bean
    @Named("V6")
    readonly v6: int = 2 * 3;
}

@Singleton
export class Engine {
    constructor(@Named("V8") private readonly cylinders: int, @Named("V6") private readonly fewer: int) {
    }

    describe(): string {
        return this.cylinders + " and " + this.fewer;
    }
}
''')

        expect: "the value the class assigned, also where no literal says it"
        getBean(context, "app.Engine").describe() == "8 and 6"

        cleanup:
        context.close()
    }

    void "a bean that a static method creates has an object on every event loop"() {
        given:
        ApplicationContext context = buildContext('''\
import { Creator } from "java:io.micronaut.core.annotation";
import { Singleton } from "java:jakarta.inject";
import type { int } from "micronaut";

@Singleton
export class Engine {
    private constructor(private readonly cylinders: int) {
    }

    @Creator
    static getDefault(): Engine {
        return new Engine(6);
    }

    start(): string {
        return "started " + this.cylinders;
    }
}
''', ["micronaut.server.port": -1, "micronaut.netty.event-loops.default.num-threads": 3], true)
        def engine = getBean(context, "app.Engine")

        expect:
        eventLoops(context).loops().collect { loop -> loop.submit { engine.start() }.get(5, TimeUnit.SECONDS) } == ["started 6"] * 3

        cleanup:
        context.close()
    }

    void "an annotation declared in TypeScript names a class of another package"() {
        when:
        String annotation = buildStubSources("app", '''\
import { Requires } from "java:io.micronaut.context.annotation";
import { ApplicationContext } from "java:io.micronaut.context";
import { annotation } from "micronaut";

export const NeedsContext = annotation(Requires({ beans: ApplicationContext }));
''')["app.NeedsContext"]

        then: "the Java annotation the build writes imports it"
        annotation.contains("import io.micronaut.context.ApplicationContext;")
        annotation.contains("beans = io.micronaut.context.ApplicationContext.class")
    }

    void "advice on a method of a factory runs around what the factory makes"() {
        given:
        ApplicationContext context = buildContext('''\
import { Around, InterceptorBean } from "java:io.micronaut.aop";
import type { MethodInterceptor, MethodInvocationContext } from "java:io.micronaut.aop";
import { Factory } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";
import { annotation } from "micronaut";

export const Timed = annotation(Around);

@Singleton
@InterceptorBean(Timed)
export class TimedInterceptor implements MethodInterceptor.Required<any, any> {
    intercept(context: MethodInvocationContext<any, any>): any {
        return `timed(${context.proceed()})`;
    }
}

export class Work {
    doWork(): string {
        return "done";
    }
}

@Factory
export class WorkFactory {
    @Timed
    @Singleton
    work(): Work {
        return new Work();
    }
}

@Singleton
export class Worker {
    constructor(private readonly work: Work) {
    }

    run(): string {
        return this.work.doWork() + (this.work instanceof Work ? " by a Work" : " by something else");
    }
}
''')

        expect: "for a call Java makes"
        getBean(context, "app.Work").doWork() == "timed(done)"

        and: "and for a call another TypeScript class makes"
        getBean(context, "app.Worker").run() == "timed(done) by a Work"

        cleanup:
        context.close()
    }

    void "an annotation declared in TypeScript with a default scope gives the scope to the classes it is put on"() {
        given: "the meta-annotation of the page on scopes, as its TypeScript tab declares it"
        ApplicationContext context = buildContext('''\
import { DefaultScope, Requires } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";
import { annotation } from "micronaut";

export class Car {
}

export const Driver = annotation(
    Requires({ classes: Car }),
    DefaultScope(Singleton) // <1>
);

@Driver
export class Chauffeur {
    name(): string {
        return "James";
    }
}
''')
        def type = context.classLoader.loadClass("app.Chauffeur")

        expect: "it is a bean, and one"
        context.getBean(type).name() == "James"
        context.getBean(type).is(context.getBean(type))
        context.getBeanDefinition(type).isSingleton()

        cleanup:
        context.close()
    }
}

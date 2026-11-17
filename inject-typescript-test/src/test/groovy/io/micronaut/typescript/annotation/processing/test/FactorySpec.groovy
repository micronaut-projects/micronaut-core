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
}

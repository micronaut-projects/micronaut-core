package io.micronaut.typescript.annotation.processing.test

import io.micronaut.context.ApplicationContext
import io.micronaut.context.exceptions.BeanInstantiationException
import io.micronaut.typescript.annotation.processing.test.fixture.Recorder
import spock.util.concurrent.PollingConditions

import java.util.concurrent.TimeUnit

/**
 * The methods Micronaut calls while it creates a bean. A bean written in TypeScript has an object on every event
 * loop, so each of them runs the methods, and the bean is created when they have.
 */
class LifecycleSpec extends AbstractTypeScriptTypeElementSpec {

    private static final String SOURCE = '''\
import { PostConstruct } from "java:jakarta.annotation";
import { Inject, Singleton } from "java:jakarta.inject";
import { Value } from "java:io.micronaut.context.annotation";
import type { Recorder } from "java:io.micronaut.typescript.annotation.processing.test.fixture";

@Singleton
export class Warm {
    @Inject
    private recorder!: Recorder;

    private state = "cold";

    @PostConstruct
    async warmUp(): Promise<void> {
        await Promise.resolve();
        await new Promise<void>(resolve => setTimeout(resolve, 20));
        this.state = "warm";
        this.recorder.record("warmed");
    }

    status(): string {
        return this.state;
    }

    reset(): void {
        this.state = "cold";
    }
}

@Singleton
export class Broken {
    @Value("${broken.how:throws}")
    private how!: string;

    @PostConstruct
    start(): void {
        if (this.how === "throws") {
            throw new RangeError("cannot start");
        }
    }
}

@Singleton
export class BrokenLater {
    @PostConstruct
    async start(): Promise<void> {
        await Promise.resolve();
        throw new RangeError("cannot start later");
    }
}
'''

    void "a bean is created when the method that runs after injection has finished on every event loop, also an async one"() {
        given:
        ApplicationContext context = buildContext(SOURCE)
        Recorder recorder = new Recorder()
        context.registerSingleton(Recorder, recorder)

        when:
        def warm = getBean(context, "app.Warm")

        then: "nothing is waited for afterwards: every loop has its object, and each has awaited what the method awaits"
        recorder.recorded().collect { it.replaceAll(/ on .*/, "") } == ["warmed", "warmed"]
        eventLoops(context).loops().collect { loop -> loop.submit { warm.status() }.get(5, TimeUnit.SECONDS) } == ["warm", "warm"]

        cleanup:
        context.close()
    }

    void "a method that fails after injection fails the bean"() {
        given:
        ApplicationContext context = buildContext(SOURCE)

        when:
        getBean(context, "app.Broken")

        then:
        def failed = thrown(BeanInstantiationException)
        failed.message.contains("cannot start")

        when: "the promise of an async one is rejected"
        getBean(context, "app.BrokenLater")

        then:
        def later = thrown(BeanInstantiationException)
        later.message.contains("cannot start later")

        cleanup:
        context.close()
    }

    void "an event loop that creates a bean runs the method on its own object and does not wait for the others"() {
        given:
        ApplicationContext context = buildContext(SOURCE)
        Recorder recorder = new Recorder()
        context.registerSingleton(Recorder, recorder)
        def loops = eventLoops(context).loops()

        when: "the first call for the bean arrives on a loop"
        def warm = loops.get(0).submit { getBean(context, "app.Warm") }.get(5, TimeUnit.SECONDS)

        then: "the bean is there, and every loop finishes what the method awaits"
        new PollingConditions(timeout: 5).eventually {
            assert recorder.recorded().size() == 2
            assert loops.collect { loop -> loop.submit { warm.status() }.get(5, TimeUnit.SECONDS) } == ["warm", "warm"]
        }

        cleanup:
        context.close()
    }

    void "an object no application context created is refused, whatever the method returns"() {
        given:
        ApplicationContext context = buildContext(SOURCE)
        def made = context.classLoader.loadClass("app.Warm").getConstructor().newInstance()

        when:
        made.reset()

        then:
        def e = thrown(IllegalStateException)
        e.message.contains("has no event loops")

        cleanup:
        context.close()
    }
}

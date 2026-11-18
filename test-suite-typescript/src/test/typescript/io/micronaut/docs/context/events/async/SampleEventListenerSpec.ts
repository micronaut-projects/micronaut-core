// tag::imports[]
import { ApplicationContext } from "java:io.micronaut.context";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { SampleEventEmitterBean } from "../SampleEventEmitterBean";
import { SampleEventListener } from "./SampleEventListener";
// end::imports[]
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";

@MicronautTest
// tag::class[]
export class SampleEventListenerSpec {

    @Test
    async testEventListenerIsNotified(): Promise<void> {
        const context = ApplicationContext.run();
        try {
            const emitter = context.getBean(SampleEventEmitterBean);
            const listener = context.getBean(SampleEventListener);
            Assertions.assertEquals(0, listener.getInvocationCounter());
            emitter.publishSampleEvent();
            await until(() => listener.getInvocationCounter() === 1, 5000);
            Assertions.assertEquals(1, listener.getInvocationCounter());
        } finally {
            context.close();
        }
    }
}

// waits, without blocking the event loop, until the condition holds or the time is up
async function until(condition: () => boolean, millis: number): Promise<void> {
    const deadline = Date.now() + millis;
    while (!condition() && Date.now() < deadline) {
        await new Promise<void>(resolve => setTimeout(resolve, 50));
    }
}
// end::class[]

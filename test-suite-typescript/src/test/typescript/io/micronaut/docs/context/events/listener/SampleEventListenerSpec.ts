import { ApplicationContext } from "java:io.micronaut.context";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { SampleEventEmitterBean } from "../SampleEventEmitterBean";
import { SampleEventListener } from "./SampleEventListener";

@MicronautTest
// tag::class[]
export class SampleEventListenerSpec {

    @Test
    testEventListenerIsNotified(): void {
        const context = ApplicationContext.run();
        try {
            const emitter = context.getBean(SampleEventEmitterBean);
            const listener = context.getBean(SampleEventListener);
            Assertions.assertEquals(0, listener.getInvocationCounter());
            emitter.publishSampleEvent();
            Assertions.assertEquals(1, listener.getInvocationCounter());
        } finally {
            context.close();
        }
    }

}
// end::class[]

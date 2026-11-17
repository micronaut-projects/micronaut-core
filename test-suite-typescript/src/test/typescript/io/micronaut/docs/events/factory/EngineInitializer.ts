import { BeanInitializedEventListener, BeanInitializingEvent } from "java:io.micronaut.context.event";
import { Singleton } from "java:jakarta.inject";
import { EngineFactory } from "./EngineFactory";

// tag::class[]
@Singleton
export class EngineInitializer implements BeanInitializedEventListener<EngineFactory> { // <4>
    onInitialized(event: BeanInitializingEvent<EngineFactory>): EngineFactory {
        const engineFactory = event.getBean();
        engineFactory.setRodLength(6.6); // <5>
        return engineFactory;
    }
}
// end::class[]

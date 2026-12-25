// tag::class[]
import { ApplicationEventPublisher } from "java:io.micronaut.context.event";
import { Inject, Singleton } from "java:jakarta.inject";
import { SampleEvent } from "./SampleEvent";

@Singleton
export class SampleEventEmitterBean {

    @Inject
    eventPublisher!: ApplicationEventPublisher<SampleEvent>;

    publishSampleEvent(): void {
        this.eventPublisher.publishEvent(new SampleEvent());
    }

}
// end::class[]

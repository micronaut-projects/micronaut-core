// tag::imports[]
import { Requires } from "java:io.micronaut.context.annotation";
import type { BeanCreatedEvent } from "java:io.micronaut.context.event";
import { BeanCreatedEventListener } from "java:io.micronaut.context.event";
import { ChannelPipelineCustomizer } from "java:io.micronaut.http.netty.channel";
import { NettyClientCustomizer } from "java:io.micronaut.http.client.netty";
import type { Channel } from "java:io.netty.channel";
import { Singleton } from "java:jakarta.inject";
import { Logbook } from "java:org.zalando.logbook";
import { LogbookClientHandler } from "java:org.zalando.logbook.netty";
// end::imports[]

// tag::class[]
@Requires({ beans: [Logbook] })
@Singleton
export class LogbookNettyClientCustomizer implements BeanCreatedEventListener<NettyClientCustomizer.Registry> { // <1>
    constructor(private readonly logbook: Logbook) {
    }

    onCreated(event: BeanCreatedEvent<NettyClientCustomizer.Registry>): NettyClientCustomizer.Registry {
        const registry = event.getBean();
        registry.register(new Customizer(this.logbook, null)); // <2>
        return registry;
    }
}

class Customizer implements NettyClientCustomizer.Required { // <3>
    constructor(private readonly logbook: Logbook, private readonly channel: Channel | null) {
    }

    specializeForChannel(channel: Channel, role: NettyClientCustomizer.ChannelRole): NettyClientCustomizer.Required {
        return new Customizer(this.logbook, channel); // <4>
    }

    onRequestPipelineBuilt(): void {
        this.channel!.pipeline().addBefore( // <5>
            ChannelPipelineCustomizer.HANDLER_MICRONAUT_HTTP_RESPONSE,
            "logbook",
            new LogbookClientHandler(this.logbook)
        );
    }
}
// end::class[]

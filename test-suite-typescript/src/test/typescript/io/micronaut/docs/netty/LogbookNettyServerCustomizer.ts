// tag::imports[]
import { Requires } from "java:io.micronaut.context.annotation";
import type { BeanCreatedEvent } from "java:io.micronaut.context.event";
import { BeanCreatedEventListener } from "java:io.micronaut.context.event";
import { ChannelPipelineCustomizer } from "java:io.micronaut.http.netty.channel";
import { NettyServerCustomizer } from "java:io.micronaut.http.server.netty";
import type { Channel } from "java:io.netty.channel";
import { Singleton } from "java:jakarta.inject";
import { Logbook } from "java:org.zalando.logbook";
import { LogbookServerHandler } from "java:org.zalando.logbook.netty";
// end::imports[]

// tag::class[]
@Requires({ beans: [Logbook] })
@Singleton
export class LogbookNettyServerCustomizer implements BeanCreatedEventListener<NettyServerCustomizer.Registry> { // <1>
    constructor(private readonly logbook: Logbook) {
    }

    onCreated(event: BeanCreatedEvent<NettyServerCustomizer.Registry>): NettyServerCustomizer.Registry {
        const registry = event.getBean();
        registry.register(new Customizer(this.logbook, null)); // <2>
        return registry;
    }
}

class Customizer implements NettyServerCustomizer.Required { // <3>
    constructor(private readonly logbook: Logbook, private readonly channel: Channel | null) {
    }

    specializeForChannel(channel: Channel, role: NettyServerCustomizer.ChannelRole): NettyServerCustomizer.Required {
        return new Customizer(this.logbook, channel); // <4>
    }

    onStreamPipelineBuilt(): void {
        this.channel!.pipeline().addBefore( // <5>
            ChannelPipelineCustomizer.HANDLER_MICRONAUT_INBOUND,
            "logbook",
            new LogbookServerHandler(this.logbook)
        );
    }
}
// end::class[]

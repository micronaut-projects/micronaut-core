import { EachBean } from "java:io.micronaut.context.annotation";
import { ChannelConfiguration } from "./ChannelConfiguration";
import { Labelled } from "./Labelled";

// tag::channel[]
@EachBean(ChannelConfiguration) // <1>
@Labelled
export class Channel {

    private readonly configuration: ChannelConfiguration;

    constructor(configuration: ChannelConfiguration) {
        this.configuration = configuration;
    }

    send(message: string): string {
        return message + " from " + this.configuration.sender;
    }
}
// end::channel[]

import { EachProperty } from "java:io.micronaut.context.annotation";

@EachProperty("labelled-channels")
export class ChannelConfiguration {

    sender: string | null = null;
}

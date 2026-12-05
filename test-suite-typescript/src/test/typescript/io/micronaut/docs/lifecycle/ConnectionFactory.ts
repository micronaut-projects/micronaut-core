// tag::class[]
import { Bean, Factory } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";
import { Connection } from "./Connection";

@Factory
export class ConnectionFactory {

    @Bean({ preDestroy: "stop" }) // <1>
    @Singleton
    connection(): Connection {
        return new Connection();
    }
}
// end::class[]

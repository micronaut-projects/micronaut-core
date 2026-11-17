// tag::imports[]
import { Bean, Context, Factory, Requires } from "java:io.micronaut.context.annotation";
import { Environment } from "java:io.micronaut.context.env";
import { StringUtils } from "java:io.micronaut.core.util";
import { ServiceInstanceList, StaticServiceInstanceList } from "java:io.micronaut.discovery";
import { NettyEmbeddedServer, NettyEmbeddedServerFactory } from "java:io.micronaut.http.server.netty";
import { NettyHttpServerConfiguration } from "java:io.micronaut.http.server.netty.configuration";
import { ServerSslConfiguration } from "java:io.micronaut.http.ssl";
import { Named } from "java:jakarta.inject";
import { Collections } from "java:java.util";
// end::imports[]

@Requires({ property: "secondary.enabled", value: StringUtils.TRUE })
// tag::class[]
@Factory
export class SecondaryNettyServer {
    static readonly SERVER_ID = "another"; // <1>

    @Named(SecondaryNettyServer.SERVER_ID)
    @Context
    @Bean({ preDestroy: "close" }) // <2>
    @Requires({ beans: Environment })
    nettyEmbeddedServer(serverFactory: NettyEmbeddedServerFactory): NettyEmbeddedServer { // <3>
        // configure server programmatically
        const configuration = new NettyHttpServerConfiguration(); // <4>
        const sslConfiguration = new ServerSslConfiguration(); // <5>
        sslConfiguration.setBuildSelfSigned(true);
        sslConfiguration.setEnabled(true);
        sslConfiguration.setPort(-1); // random port
        const embeddedServer = serverFactory.build(configuration, sslConfiguration); // <6>
        embeddedServer.start(); // <7>
        return embeddedServer; // <8>
    }

    @Bean
    serviceInstanceList( // <9>
            @Named(SecondaryNettyServer.SERVER_ID) nettyEmbeddedServer: NettyEmbeddedServer): ServiceInstanceList {
        return new StaticServiceInstanceList(
            SecondaryNettyServer.SERVER_ID,
            Collections.singleton(nettyEmbeddedServer.getURI())
        );
    }
}
// end::class[]

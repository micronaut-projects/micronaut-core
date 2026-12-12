import { Requires } from "java:io.micronaut.context.annotation";
// tag::imports[]
import { Prototype } from "java:io.micronaut.context.annotation";
import { ServiceInstance } from "java:io.micronaut.discovery";
import { LoadBalancerStrategy } from "java:io.micronaut.http.client.loadbalance";
import { Named } from "java:jakarta.inject";
import type { JavaList } from "micronaut";
// end::imports[]

@Requires({ property: "spec.name", value: "PrimaryStrategyTest" })
// tag::class[]
@Prototype // <1>
@Named("primary") // <2>
export class PrimaryStrategy implements LoadBalancerStrategy.Required {

    select(available: JavaList<ServiceInstance>, discriminator: unknown | null): ServiceInstance {
        return available.get(0); // <3>
    }
}
// end::class[]

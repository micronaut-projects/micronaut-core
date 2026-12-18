import { Property } from "java:io.micronaut.context.annotation";
import { LoadBalancerResolver } from "java:io.micronaut.http.client";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";

@Property({ name: "spec.name", value: "PrimaryStrategyTest" })
@Property({ name: "micronaut.http.services.foo.urls", value: "http://foo1,http://foo2" })
@Property({ name: "micronaut.http.services.foo.load-balancer-strategy", value: "primary" })
@MicronautTest({ startApplication: false })
export class PrimaryStrategyTest {

    @Inject
    private loadBalancerResolver!: LoadBalancerResolver;

    @Test
    async theNamedStrategyBeanPicksTheInstance(): Promise<void> {
        const loadBalancer = this.loadBalancerResolver.resolve("foo").orElseThrow();
        for (let i = 0; i < 3; i++) {
            // a publisher of one instance: read with for await, where Java blocks on it
            const hosts: string[] = [];
            for await (const instance of loadBalancer.select()) {
                hosts.push(instance.getURI().getHost());
            }
            Assertions.assertEquals("foo1", hosts.join(","));
        }
    }
}

import { ApplicationContext } from "java:io.micronaut.context";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { Cache } from "./Cache";
import { Connection } from "./Connection";
import { PreDestroyBean } from "./PreDestroyBean";

// The Java test stops the context. A test written in TypeScript runs on an event loop of the context it is given,
// which cannot wait for that context to stop: it has the context destroy the beans, which runs the same methods.
@MicronautTest
export class PreDestroyBeanSpec {
    @Inject
    private ctx!: ApplicationContext;

    @Test
    testBeanClosingOnContextClose(): void {
        // tag::start[]
        const preDestroyBean = this.ctx.getBean(PreDestroyBean);
        const connection = this.ctx.getBean(Connection);
        const cache = this.ctx.getBean(Cache);
        this.ctx.destroyBean(PreDestroyBean);
        this.ctx.destroyBean(Connection);
        this.ctx.destroyBean(Cache);
        // end::start[]

        Assertions.assertTrue(preDestroyBean.stopped);
        Assertions.assertTrue(connection.stopped);
        Assertions.assertTrue(cache.flushed);
    }
}

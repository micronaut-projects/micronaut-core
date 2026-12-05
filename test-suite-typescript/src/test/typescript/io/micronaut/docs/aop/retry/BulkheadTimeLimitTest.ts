import { ApplicationContext } from "java:io.micronaut.context";
import { BulkheadRegistry } from "java:io.micronaut.retry";
import { BulkheadFullException, TimeLimitExceededException } from "java:io.micronaut.retry.exception";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { IllegalStateException } from "java:java.lang";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { ReportService } from "./ReportService";

// What a promise is rejected with, where Java's test has assertThrows
async function thrownBy(promise: Promise<unknown>): Promise<unknown> {
    try {
        await promise;
    } catch (e) {
        return e;
    }
    return Assertions.fail("nothing was thrown");
}

// Java's test starts a context for each test; here the tests share one, and no two use the same bulkhead.
@MicronautTest
export class BulkheadTimeLimitTest {

    @Inject
    private context!: ApplicationContext;

    @Test
    async testBulkheadRefusesACallBeyondItsLimit(): Promise<void> {
        const service = this.context.getBean(ReportService);

        const first = service.render("first");
        const second = service.render("second");
        Assertions.assertInstanceOf(BulkheadFullException, await thrownBy(service.render("third")));
        Assertions.assertFalse(service.isStarted("third"));

        // a call that ends gives its place to the next
        service.finish("first");
        Assertions.assertEquals("first done", await first);
        const fourth = service.render("fourth");
        Assertions.assertTrue(service.isStarted("fourth"));

        service.finish("second");
        service.finish("fourth");
        Assertions.assertEquals("second done", await second);
        Assertions.assertEquals("fourth done", await fourth);
    }

    @Test
    async testMethodsOfOneNameShareThePlacesAndWaitForOne(): Promise<void> {
        const service = this.context.getBean(ReportService);
        const registry = this.context.getBean(BulkheadRegistry);

        const stored = service.store("stored");
        const loaded = service.load("loaded");

        // the second waits for the one place of the bulkhead
        Assertions.assertFalse(service.isStarted("loaded"));
        Assertions.assertEquals(1, registry.findSnapshot("archive").orElseThrow().active());
        Assertions.assertEquals(1, registry.findSnapshot("archive").orElseThrow().waiting());

        service.finish("stored");
        Assertions.assertEquals("stored done", await stored);
        // the second goes on with a thread of the blocking executor, which calls it on its event loop
        for (let waited = 0; !service.isStarted("loaded") && waited < 5000; waited += 10) {
            await new Promise(resolve => setTimeout(resolve, 10));
        }
        Assertions.assertTrue(service.isStarted("loaded"));
        service.finish("loaded");
        Assertions.assertEquals("loaded done", await loaded);
        Assertions.assertEquals(0, registry.findSnapshot("archive").orElseThrow().active());
    }

    @Test
    async testTimeLimitFailsACallThatTakesTooLong(): Promise<void> {
        const service = this.context.getBean(ReportService);

        Assertions.assertInstanceOf(TimeLimitExceededException, await thrownBy(service.export("late")));

        const inTime = service.export("in time");
        service.finish("in time");
        Assertions.assertEquals("in time done", await inTime);
    }

    @Test
    testTimeLimitRefusesAMethodThatIsNotAsync(): void {
        const service = this.context.getBean(ReportService);

        Assertions.assertThrows(IllegalStateException, () => service.title("report"));
    }
}

import { Property } from "java:io.micronaut.context.annotation";
import { TransactionMode } from "java:io.micronaut.test.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { ApplicationContext } from "java:io.micronaut.context";
import { TestTransactions } from "java:example.transactions";
import { inject } from "micronaut/test";
import { expect, it } from "vitest";

@MicronautTest({ transactional: false, transactionMode: TransactionMode.SINGLE_TRANSACTION })
@Property({ name: "example.transactions", value: "true" })
class UntransactionalTests {
}

it("runs without a transaction where the file asks for none", () => {
    expect(inject(ApplicationContext).containsBean(TestTransactions)).toBe(false);
});

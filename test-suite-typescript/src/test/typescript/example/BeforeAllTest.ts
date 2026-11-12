import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { AfterAll, Assertions, BeforeAll, Test } from "java:org.junit.jupiter.api";
import { Greeter } from "./greeter";

// What runs once for all tests of a class is a static method, as it is in Java. It runs on the event loop the tests
// run on, so what it leaves in a static field every test finds.
// tag::test[]
@MicronautTest
export class BeforeAllTest {
    private static names: string[] = [];
    private static ran = 0;

    constructor(private readonly greeter: Greeter) {
    }

    @BeforeAll
    static prepare(): void {
        BeforeAllTest.names.push("Sam");
    }

    @BeforeAll
    static async prepareLater(): Promise<void> { // <1>
        await Promise.resolve();
        BeforeAllTest.names.push("Alex");
    }

    @Test
    greetsEveryone(): void {
        BeforeAllTest.ran++;
        Assertions.assertEquals("Hello Sam, Hello Alex", [...BeforeAllTest.names].sort().reverse().map(name => this.greeter.greet(name)).join(", "));
    }

    @Test
    findsTheSameNames(): void {
        BeforeAllTest.ran++;
        Assertions.assertEquals(2, BeforeAllTest.names.length);
    }

    @AfterAll
    static finish(): void {
        Assertions.assertEquals(2, BeforeAllTest.ran);
        BeforeAllTest.names.length = 0;
    }
}
// end::test[]

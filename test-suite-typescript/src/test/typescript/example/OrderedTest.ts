import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Assertions, Test, TestMethodOrder, Order, MethodOrderer } from "java:org.junit.jupiter.api";
import { Greeter } from "./greeter";

@MicronautTest
@TestMethodOrder(MethodOrderer.OrderAnnotation)
export class OrderedTest {
    private static seen = 0;

    constructor(private readonly greeter: Greeter) {
    }

    @Test
    @Order(1)
    first(): void {
        OrderedTest.seen++;
        Assertions.assertEquals("Hello Sam", this.greeter.greet("Sam"));
    }

    @Test
    @Order(2)
    second(): void {
        OrderedTest.seen++;
        Assertions.assertTrue(OrderedTest.seen === 2);
    }
}

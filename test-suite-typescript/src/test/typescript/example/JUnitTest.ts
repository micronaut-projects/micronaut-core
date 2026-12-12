import { Property } from "java:io.micronaut.context.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Assertions, Disabled, DisplayName, RepeatedTest, Test, TestInfo, RepetitionInfo, Timeout, Tag } from "java:org.junit.jupiter.api";
import { ParameterizedTest } from "java:org.junit.jupiter.params";
import { EnumSource, MethodSource } from "java:org.junit.jupiter.params.provider";
import { ApplicationContext } from "java:io.micronaut.context";
import { HttpMethod } from "java:io.micronaut.http";
import { String as JavaString } from "java:java.lang";

@MicronautTest
export class JUnitTest {
    constructor(private readonly context: ApplicationContext) {
    }

    static names(): string[] {
        return ["Ada", "Sam"];
    }

    @ParameterizedTest
    @MethodSource(["names"])
    isGivenWhatAMethodReturns(name: string): void {
        Assertions.assertEquals(3, name.length);
    }

    @ParameterizedTest
    @EnumSource({ value: HttpMethod, names: ["GET", "PUT"] })
    isGivenConstants(method: HttpMethod): void {
        Assertions.assertEquals(3, method.name().length);
    }

    @RepeatedTest(2)
    isRepeated(info: RepetitionInfo): void {
        Assertions.assertEquals(2, info.getTotalRepetitions());
    }

    @Test
    @DisplayName("has a name")
    @Tag("named")
    @Timeout(5)
    isNamed(info: TestInfo): void {
        Assertions.assertEquals("has a name", info.getDisplayName());
        Assertions.assertTrue(info.getTags().contains("named"));
    }

    @Test
    @Disabled("not now")
    isDisabled(): void {
        Assertions.fail("a disabled test ran");
    }

    @Test
    @Property({ name: "junit.value", value: "of the test" })
    hasAProperty(): void {
        Assertions.assertEquals("of the test", this.context.getProperty("junit.value", JavaString).orElse(null));
    }
}

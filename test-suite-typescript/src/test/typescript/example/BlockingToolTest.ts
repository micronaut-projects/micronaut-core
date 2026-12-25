import { Questions } from "java:example.questions";
import { TaskExecutors } from "java:io.micronaut.scheduling";
import { ExecuteOn } from "java:io.micronaut.scheduling.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { AfterAll, Assertions, BeforeAll, BeforeEach, Test } from "java:org.junit.jupiter.api";

// tag::test[]
@MicronautTest
@ExecuteOn(TaskExecutors.BLOCKING)
export class BlockingToolTest {
    // end::test[]
    private static ran: string[] = [];
    private question = "";
    // tag::test[]
    constructor(private readonly questions: Questions) {
    }
    // end::test[]

    @BeforeAll
    static prepare(): void {
        BlockingToolTest.ran.push("prepared");
    }

    @BeforeEach
    choose(): void {
        this.question = "Who";
    }
    // tag::test[]

    @Test
    waitsForJavaThatCallsTypeScript(): void {
        const answers = this.questions.ask("Who").answers(); // blocks, while a TypeScript bean answers
        Assertions.assertEquals("Who? Sam", answers.get(0));
        // end::test[]
        BlockingToolTest.ran.push("waited");
        // tag::test[]
    }
    // end::test[]

    @Test
    async goesOnWhereItWasAfterAPromise(): Promise<void> {
        await new Promise<void>(resolve => setTimeout(resolve, 5));
        Assertions.assertEquals(this.question + "? Sam", this.questions.ask(this.question).answers().get(0));
        BlockingToolTest.ran.push("awaited");
    }

    @AfterAll
    static finish(): void {
        Assertions.assertEquals("awaited, prepared, waited", BlockingToolTest.ran.sort().join(", "));
        BlockingToolTest.ran = [];
    }
    // tag::test[]
}
// end::test[]

// One marked method: the object of the test is one, so all of it runs where that method may block
@MicronautTest
export class OneBlockingMethodTest {
    private question = "";

    constructor(private readonly questions: Questions) {
    }

    @BeforeEach
    choose(): void {
        this.question = "Which";
    }

    @Test
    @ExecuteOn(TaskExecutors.IO)
    waitsForJava(): void {
        Assertions.assertEquals("Which? Sam", this.questions.ask(this.question).answers().get(0));
    }

    @Test
    isTheSameObject(): void {
        Assertions.assertEquals("Which", this.question);
    }
}

// The one marked method is static: the tests run where it left what they read
@MicronautTest
export class BlockingHookTest {
    private static answer = "";

    @BeforeAll
    @ExecuteOn(TaskExecutors.IO)
    static ask(questions: Questions): void {
        BlockingHookTest.answer = questions.ask("What").answers().get(0);
    }

    @Test
    readsWhatTheHookAsked(): void {
        Assertions.assertEquals("What? Sam", BlockingHookTest.answer);
    }
}

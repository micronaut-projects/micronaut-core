import { ApplicationContext } from "java:io.micronaut.context";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { ProgrammaticBookService } from "./ProgrammaticBookService";

@MicronautTest
export class ProgrammaticRetrySpec {

    @Inject
    private context!: ApplicationContext;

    @Test
    async testProgrammaticRetryExamples(): Promise<void> {
        const service = this.context.getBean(ProgrammaticBookService);

        Assertions.assertEquals("The Stand", service.listBooks()[0].getTitle());

        Assertions.assertEquals("The Stand", (await service.findBook("The Stand")).getTitle());

        Assertions.assertEquals("The Stand", service.findBookWithCircuitBreaker("The Stand").getTitle());

        const books: string[] = [];
        for await (const book of service.streamBooks()) {
            books.push(book.getTitle());
        }
        Assertions.assertEquals("The Stand", books[0]);
    }
}

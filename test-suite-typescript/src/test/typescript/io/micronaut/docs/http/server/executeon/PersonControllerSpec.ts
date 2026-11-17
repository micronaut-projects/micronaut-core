import { Get } from "java:io.micronaut.http.annotation";
import { Client } from "java:io.micronaut.http.client.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { provided } from "micronaut";
import { Person } from "../reactive/PersonService";

@Client("/executeOn/people")
export class ExecuteOnPersonClient {
    @Get("/{name}")
    byName(name: string): Promise<Person> {
        return provided();
    }
}

// The Java example has no test: this one says that the route answers.
@MicronautTest
export class PersonControllerSpec {
    @Inject
    private client!: ExecuteOnPersonClient;

    @Test
    async testByName(): Promise<void> {
        const person = await this.client.byName("Fred");

        Assertions.assertEquals("Fred", person.name);
        Assertions.assertEquals(18, person.age);
    }
}

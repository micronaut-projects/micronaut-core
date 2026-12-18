import { Property } from "java:io.micronaut.context.annotation";
import { HttpRequest } from "java:io.micronaut.http";
import { HttpClient } from "java:io.micronaut.http.client";
import { Client } from "java:io.micronaut.http.client.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";

@MicronautTest
@Property({ name: "spec.name", value: "HelloRoutesTest" })
export class HelloRoutesTest {
    @Inject
    @Client("/")
    private client!: HttpClient;

    @Test
    async theHandlerAnswers(): Promise<void> {
        Assertions.assertEquals("Hello World", await this.client.retrieve(HttpRequest.GET("/hello/World")));
    }

    // the handler is a function of one event loop, and the requests arrive on all of them
    @Test
    async theHandlerAnswersManyRequestsAtOnce(): Promise<void> {
        const calls: PromiseLike<string | null>[] = [];
        for (let i = 0; i < 64; i++) {
            calls.push(this.client.retrieve(HttpRequest.GET("/hello/" + i)));
        }
        const answers = await Promise.all(calls);
        for (let i = 0; i < 64; i++) {
            Assertions.assertEquals("Hello " + i, answers[i]);
        }
    }
}

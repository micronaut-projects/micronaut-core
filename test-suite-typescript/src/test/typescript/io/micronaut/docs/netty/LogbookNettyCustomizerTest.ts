import { LogbookFactory } from "java:example.netty";
import { Property, Requires } from "java:io.micronaut.context.annotation";
import { Controller, Get } from "java:io.micronaut.http.annotation";
import { HttpClient } from "java:io.micronaut.http.client";
import { Client } from "java:io.micronaut.http.client.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";

@Requires({ property: "spec.name", value: "LogbookNettyCustomizerTest" })
@Controller("/logged")
export class LoggedController {
    @Get
    index(): string {
        return "seen";
    }
}

@Property({ name: "spec.name", value: "LogbookNettyCustomizerTest" })
@MicronautTest
export class LogbookNettyCustomizerTest {
    @Inject
    @Client("/")
    private client!: HttpClient;

    @Inject
    private entries!: LogbookFactory.Entries;

    @Test
    async serverAndClientLogTheExchange(): Promise<void> {
        Assertions.assertEquals("seen", await this.client.retrieve("/logged"));

        const lines = [...this.entries.lines()].sort();
        Assertions.assertEquals("request GET /logged,request GET /logged,response 200,response 200", lines.join(","));
    }

    @Test
    async aSecondExchangeOnTheConnectionIsLoggedToo(): Promise<void> {
        const before = this.entries.lines().size();
        await this.client.retrieve("/logged");
        await this.client.retrieve("/logged");

        Assertions.assertEquals(before + 8, this.entries.lines().size());
    }
}

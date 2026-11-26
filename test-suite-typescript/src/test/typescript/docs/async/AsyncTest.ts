import { Property } from "java:io.micronaut.context.annotation";
import { HttpRequest, HttpStatus, MediaType } from "java:io.micronaut.http";
import { HttpClient } from "java:io.micronaut.http.client";
import { Client } from "java:io.micronaut.http.client.annotation";
import { MultipartBody } from "java:io.micronaut.http.client.multipart";
import { EmbeddedServer } from "java:io.micronaut.runtime.server";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { String as JavaString } from "java:java.lang";
import { URI } from "java:java.net";
import { HttpClient as JdkHttpClient, WebSocket } from "java:java.net.http";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { WebSocketRoutesClient } from "../../io/micronaut/docs/server/functional/WebSocketRoutesClient";

// The examples of the page on promises and blocking calls
@Property({ name: "spec.name", value: "AsyncTest" })
@MicronautTest
export class AsyncTest {
    @Inject
    @Client("/")
    private client!: HttpClient;

    @Inject
    private server!: EmbeddedServer;

    @Test
    async aRouteThatReturnsAPromiseAnswersWhenItSettles(): Promise<void> {
        Assertions.assertEquals("HELLO SAM", await this.client.retrieve(HttpRequest.GET("/greetings/later/sam")));
    }

    @Test
    async aRouteHasItsRequestAfterAnAwait(): Promise<void> {
        Assertions.assertEquals("HELLO SAM from ann", await this.client.retrieve(HttpRequest.GET("/callers/greeted?name=ann")));
    }

    @Test
    async routesThatWaitAtTheSameTimeEachHaveTheirOwnRequest(): Promise<void> {
        const names = ["ann", "bo", "cleo", "dee", "ed", "fay", "gus", "hana", "ike", "jo", "kim", "lea", "mo", "nell", "oz", "pia"];
        const answers = await Promise.all(names.map(async (name) => String(await this.client.retrieve(HttpRequest.GET("/callers/seen?name=" + name)))));
        Assertions.assertEquals(
            names.map((name) => Array(6).fill(name).join(" ")).join("\n"),
            answers.join("\n"));
    }

    @Test
    async routesThatAwaitOnePromiseEachHaveTheirOwnRequest(): Promise<void> {
        // more requests at a time than there are event loops, so that some of them share a loop and its promise
        const names = Array.from({ length: 96 }, (_, i) => "caller" + i);
        for (let round = 0; round < 3; round++) {
            const answers = await Promise.all(names.map(async (name) => String(await this.client.retrieve(HttpRequest.GET("/callers/shared?name=" + name)))));
            Assertions.assertEquals(names.map((name) => "HELLO from " + name).join("\n"), answers.join("\n"));
        }
    }

    @Test
    async aRouteMarkedExecuteOnBlocksAThreadOfTheExecutor(): Promise<void> {
        const body = MultipartBody.builder()
            .addPart("file", "notes.txt", MediaType.TEXT_PLAIN_TYPE, new TextEncoder().encode("some notes"))
            .build();
        const response = await this.client.exchange(
            HttpRequest.POST("/uploads/completed", body)
                .contentType(MediaType.MULTIPART_FORM_DATA)
                .accept(MediaType.TEXT_PLAIN_TYPE),
            JavaString
        );
        Assertions.assertEquals(HttpStatus.OK.getCode(), response!.code());
        Assertions.assertEquals("Uploaded", response!.getBody().get());
    }

    @Test
    async aFilterMarkedExecuteOnWaitsForTheResponse(): Promise<void> {
        const response = await this.client.exchange(HttpRequest.GET("/traced/hello"), JavaString);
        Assertions.assertEquals("true", response!.getHeaders().get("X-Trace-Enabled"));
        Assertions.assertEquals("hello", response!.getBody().get());
    }

    @Test
    async anAsyncGeneratorIsThePublisherAJavaMethodTakes(): Promise<void> {
        const http = JdkHttpClient.newHttpClient();
        try {
            const ticks = new WebSocketRoutesClient();
            const ws = await http.newWebSocketBuilder()
                .buildAsync(URI.create("ws://localhost:" + this.server.getPort() + "/ticks"), ticks);
            Assertions.assertEquals("tick 1", await ticks.next());
            Assertions.assertEquals("tick 2", await ticks.next());
            Assertions.assertEquals("tick 3", await ticks.next());
            await ws.sendClose(WebSocket.NORMAL_CLOSURE, "done");
        } finally {
            http.shutdownNow();
        }
    }
}

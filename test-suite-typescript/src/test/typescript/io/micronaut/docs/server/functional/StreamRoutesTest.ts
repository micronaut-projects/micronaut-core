import { Property } from "java:io.micronaut.context.annotation";
import { HttpRequest, HttpStatus, MediaType, MutableHttpRequest } from "java:io.micronaut.http";
import { HttpClient } from "java:io.micronaut.http.client";
import { Client } from "java:io.micronaut.http.client.annotation";
import { HttpClientResponseException } from "java:io.micronaut.http.client.exceptions";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { String as JavaString } from "java:java.lang";
import { Assertions, Test } from "java:org.junit.jupiter.api";

@Property({ name: "spec.name", value: "StreamRoutesTest" })
@MicronautTest
export class StreamRoutesTest {
    @Inject
    @Client("/")
    private client!: HttpClient;

    @Test
    async theRoutesStreamTheirResponses(): Promise<void> {
        const http = this.client;
        Assertions.assertEquals("id: 3\ndata: 3\n\nid: 2\ndata: 2\n\nid: 1\ndata: 1\n\n", await http.retrieve(HttpRequest.GET("/countdown/3")));
        Assertions.assertEquals("data: tick 1\n\ndata: tick 2\n\ndata: tick 3\n\n", await http.retrieve(HttpRequest.GET("/ticks")));
        Assertions.assertEquals("data: a\n\ndata: b\n\n", await http.retrieve(HttpRequest.POST("/words", "a b").contentType(MediaType.TEXT_PLAIN_TYPE)));
        Assertions.assertEquals("[1,2,3]", await http.retrieve(HttpRequest.GET("/numbers")));
        // an error before the first event is answered by the error routes
        Assertions.assertEquals("data: order 1 shipped\n\n", await http.retrieve(HttpRequest.GET("/orders/1/updates")));
        try {
            await http.retrieve(HttpRequest.GET("/orders/2/updates"));
            Assertions.fail("expected a 404");
        } catch (e) {
            if (!(e instanceof HttpClientResponseException)) {
                throw e;
            }
            Assertions.assertEquals(HttpStatus.NOT_FOUND, e.getStatus());
        }
        // after it, as an event
        Assertions.assertEquals("data: started\n\ndata: done\n\n", await http.retrieve(HttpRequest.GET("/jobs/1")));
        Assertions.assertEquals("data: started\n\nevent: error\ndata: the job failed\n\n", await http.retrieve(HttpRequest.GET("/jobs/2")));
        // a reconnecting client resumes after the last event it received
        Assertions.assertEquals("id: 1\nretry: 5000\ndata: item 1\n\nid: 2\ndata: item 2\n\nid: 3\ndata: item 3\n\n", await http.retrieve(HttpRequest.GET("/feed")));
        Assertions.assertEquals("id: 2\nretry: 5000\ndata: item 2\n\nid: 3\ndata: item 3\n\n", await http.retrieve(HttpRequest.GET("/feed").header("Last-Event-ID", "1")));
        const notified = await http.exchange(message("notify"), JavaString);
        Assertions.assertEquals(HttpStatus.ACCEPTED, notified!.getStatus());
        Assertions.assertEquals("s-1", notified!.getHeaders().get("Session-Id"));
        Assertions.assertEquals('{"result":"pong"}', await http.retrieve(message("ping")));
        Assertions.assertEquals("data: received hello\n\n", await http.retrieve(message("hello")));
        // a client that accepts only JSON
        Assertions.assertEquals('{"result":"pong"}', await http.retrieve(HttpRequest.POST("/messages", "ping")
            .contentType(MediaType.TEXT_PLAIN_TYPE).accept(MediaType.APPLICATION_JSON_TYPE)));
    }
}

function message(message: string): MutableHttpRequest<string> {
    return HttpRequest.POST("/messages", message)
        .contentType(MediaType.TEXT_PLAIN_TYPE)
        .accept(MediaType.APPLICATION_JSON_TYPE, MediaType.TEXT_EVENT_STREAM_TYPE);
}

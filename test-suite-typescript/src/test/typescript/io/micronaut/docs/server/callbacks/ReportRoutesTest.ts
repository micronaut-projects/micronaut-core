import { Property } from "java:io.micronaut.context.annotation";
import { HttpRequest } from "java:io.micronaut.http";
import { HttpClient } from "java:io.micronaut.http.client";
import { Client } from "java:io.micronaut.http.client.annotation";
import { EmbeddedServer } from "java:io.micronaut.runtime.server";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Socket } from "java:java.net";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import type { int } from "micronaut";
import { Reports } from "./Reports";

@Property({ name: "spec.name", value: "ReportRoutesTest" })
// Reports keeps the reports in a field, which every event loop has for itself: the test and the route share one loop
@Property({ name: "micronaut.netty.event-loops.default.num-threads", value: "1" })
@MicronautTest
export class ReportRoutesTest {
    @Inject
    @Client("/")
    private client!: HttpClient;

    @Inject
    private server!: EmbeddedServer;

    @Inject
    private reports!: Reports;

    @Test
    async theRouteSeesTheOutcomeAndTheAbandonment(): Promise<void> {
        this.reports.generate("1").complete("report 1");
        Assertions.assertEquals("report 1", await this.client.retrieve(HttpRequest.GET("/reports/1")));
        Assertions.assertNull(await this.reports.outcome("1"));

        const report = this.reports.generate("2");
        const socket = new Socket(this.server.getHost(), this.server.getPort());
        try {
            const out = socket.getOutputStream();
            out.write(ascii("GET /reports/2 HTTP/1.1\r\nHost: localhost\r\n\r\n"));
            out.flush();
            const deadline = Date.now() + 10_000;
            while (report.requests < 2 && Date.now() < deadline) {
                await new Promise(resolve => setTimeout(resolve, 20));
            }
        } finally {
            socket.close();
        }
        // the client went away: the work is cancelled, and the outcome is the closed connection
        Assertions.assertNotNull(await this.reports.outcome("2"));
        Assertions.assertTrue(report.cancelled);
    }
}

function ascii(text: string): int[] {
    return Array.from(text, character => character.charCodeAt(0));
}
